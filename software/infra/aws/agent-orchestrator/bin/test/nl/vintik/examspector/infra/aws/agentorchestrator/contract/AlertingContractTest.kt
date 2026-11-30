package nl.vintik.examspector.infra.aws.agentorchestrator.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Configuration-contract test for the alerting added by the Well-Architected finding F-01 (spec 07, design
 * sections 3 and 8): four alarms, one encrypted topic, three metric filters on the runner log group.
 *
 * `InspectionRunner.run` records FAILED and returns normally, so Lambda `Errors` stays 0 for a handled failure;
 * only the metric filter on the existing `store=fail` line can see it. Every assertion here fails with the name of
 * the missing or wrong resource, so a red run says what is absent rather than throwing a bare NPE.
 * Runs on every build; no model, no AWS.
 *
 * Intrinsics resolve to their scalar (`!Ref X` is `"X"`, `!GetAtt X.Arn` is `"X.Arn"`), see [SamTemplate].
 */
class AlertingContractTest {

    private val template: Map<String, Any?> by lazy { SamTemplate.load() }

    private val alarmIds = listOf("FailedInspectionsAlarm", "RunnerErrorsAlarm", "RunnerThrottlesAlarm", "ApiServerErrorsAlarm")

    private val filterPatterns = mapOf(
        "FailedInspectionsMetricFilter" to "store=fail",
        "CompletedInspectionsMetricFilter" to "store=complete",
        "FeatureUnavailableMetricFilter" to "feature-unavailable",
    )

    @Suppress("UNCHECKED_CAST")
    private fun resource(id: String, type: String): Map<String, Any?> {
        val resource = SamTemplate.resources(template)[id]
        assertNotNull(resource, "F-01: resource $id ($type) is absent from deployment/aws/sam/template.yaml")
        assertEquals(type, resource["Type"], "F-01: resource $id must be of type $type")
        return resource["Properties"] as? Map<String, Any?> ?: error("resource $id has no Properties")
    }

    private fun alarm(id: String): Map<String, Any?> = resource(id, "AWS::CloudWatch::Alarm")

    private fun filter(id: String): Map<String, Any?> = resource(id, "AWS::Logs::MetricFilter")

    @Suppress("UNCHECKED_CAST")
    private fun list(properties: Map<String, Any?>, key: String): List<Any?> =
        (properties[key] as? List<Any?>).orEmpty()

    @Suppress("UNCHECKED_CAST")
    private fun dimensions(alarm: Map<String, Any?>): Map<String, String> =
        list(alarm, "Dimensions").associate { d ->
            val dim = d as Map<String, Any?>
            dim["Name"].toString() to dim["Value"].toString()
        }

    @Suppress("UNCHECKED_CAST")
    private fun transformation(filter: Map<String, Any?>): Map<String, Any?> {
        val all = list(filter, "MetricTransformations")
        assertEquals(1, all.size, "a metric filter must publish exactly one metric")
        return all.single() as Map<String, Any?>
    }

    @Test
    fun `the four F-01 alarms exist`() {
        alarmIds.forEach { alarm(it) }
    }

    @Test
    fun `every alarm notifies AlertTopic on both ALARM and OK`() {
        alarmIds.forEach { id ->
            val props = alarm(id)
            assertEquals(listOf<Any?>("AlertTopic"), list(props, "AlarmActions"), "$id AlarmActions must be exactly AlertTopic")
            assertEquals(listOf<Any?>("AlertTopic"), list(props, "OKActions"), "$id OKActions must be exactly AlertTopic")
        }
    }

    @Test
    fun `alarm names share the examspector prefix and the failed-inspections name is fixed`() {
        alarmIds.forEach { id ->
            val name = alarm(id)["AlarmName"].toString()
            assertTrue(name.startsWith("examspector-"), "$id AlarmName '$name' must start with 'examspector-'")
        }
        assertEquals(
            "examspector-failed-inspections",
            alarm("FailedInspectionsAlarm")["AlarmName"],
            "operations.md and the demo plans depend on this exact alarm name",
        )
    }

    @Test
    fun `alarms treat missing data as not breaching and evaluate every 60 seconds`() {
        alarmIds.forEach { id ->
            val props = alarm(id)
            assertEquals("notBreaching", props["TreatMissingData"], "$id TreatMissingData")
            assertEquals(60, props["Period"], "$id Period")
        }
    }

    @Test
    fun `the failed-inspections alarm reads the metric the filter publishes`() {
        val published = transformation(filter("FailedInspectionsMetricFilter"))
        val alarm = alarm("FailedInspectionsAlarm")
        assertEquals("ExamSpector", published["MetricNamespace"])
        assertEquals("FailedInspections", published["MetricName"])
        assertEquals(published["MetricNamespace"], alarm["Namespace"], "alarm Namespace must equal the filter's MetricNamespace")
        assertEquals(published["MetricName"], alarm["MetricName"], "alarm MetricName must equal the filter's MetricName")
        assertEquals(emptyList<Any?>(), list(alarm, "Dimensions"), "the filter publishes no dimensions, so the alarm must use none")
    }

    @Test
    fun `runner alarms read AWS Lambda Errors and Throttles for the runner function`() {
        mapOf("RunnerErrorsAlarm" to "Errors", "RunnerThrottlesAlarm" to "Throttles").forEach { (id, metric) ->
            val props = alarm(id)
            assertEquals("AWS/Lambda", props["Namespace"], "$id Namespace")
            assertEquals(metric, props["MetricName"], "$id MetricName")
            val function = dimensions(props)["FunctionName"]
            assertNotNull(function, "$id must carry a FunctionName dimension")
            assertTrue(
                function == "examspector-inspection-runner" || function == "InspectionRunnerFunction",
                "$id FunctionName '$function' must be the runner (literal name or !Ref InspectionRunnerFunction)",
            )
        }
    }

    @Test
    fun `the API alarm reads 5XXError for the stack-named API on stage prod`() {
        val props = alarm("ApiServerErrorsAlarm")
        assertEquals("AWS/ApiGateway", props["Namespace"])
        assertEquals("5XXError", props["MetricName"])
        val dims = dimensions(props)
        assertTrue(
            dims["ApiName"] == "AWS::StackName" || dims["ApiName"] == "exam-spector",
            "ApiName '${dims["ApiName"]}' must be !Ref AWS::StackName (SAM names the API after the stack)",
        )
        assertEquals("prod", dims["Stage"], "Stage dimension")
    }

    @Test
    fun `AlertTopic is encrypted with the stack key`() {
        val topic = resource("AlertTopic", "AWS::SNS::Topic")
        assertTrue(
            topic["KmsMasterKeyId"].toString().startsWith("StackKmsKey"),
            "AlertTopic KmsMasterKeyId '${topic["KmsMasterKeyId"]}' must reference StackKmsKey",
        )
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun `the email subscription is conditional on the email parameter`() {
        resource("AlertTopicEmailSubscription", "AWS::SNS::Subscription")
        val conditionName = SamTemplate.resources(template).getValue("AlertTopicEmailSubscription")["Condition"]
        assertNotNull(conditionName, "AlertTopicEmailSubscription must declare a Condition")
        val conditions = template["Conditions"] as Map<String, Any?>
        val definition = conditions[conditionName.toString()]
        assertNotNull(definition, "Condition $conditionName is not defined under Conditions")
        assertTrue("AlarmNotificationEmail" in definition.toString(), "Condition $conditionName must test AlarmNotificationEmail")
        assertTrue("AlarmNotificationEmail" in (template["Parameters"] as Map<String, Any?>), "parameter AlarmNotificationEmail is absent")
    }

    @Test
    fun `no email address literal appears anywhere in the template`() {
        val addresses = EMAIL.findAll(SamTemplate.locate().readText()).map { it.value }.toList()
        assertEquals(emptyList(), addresses.map { "<address redacted>" }, "the template must not contain an email address")
    }

    @Test
    fun `metric filters target the runner log group with the exact patterns and no dimensions`() {
        filterPatterns.forEach { (id, pattern) ->
            val props = filter(id)
            assertEquals("InspectionRunnerFunctionLogGroup", props["LogGroupName"].toString(), "$id must reference the runner log group")
            assertEquals("\"$pattern\"", props["FilterPattern"].toString().trim(), "$id FilterPattern")
            val t = transformation(props)
            assertEquals("ExamSpector", t["MetricNamespace"], "$id MetricNamespace")
            assertTrue("Dimensions" !in t, "$id MetricTransformation must declare no Dimensions")
        }
    }

    @Test
    fun `OperationsDashboard exists and references the four alarms and the three metrics`() {
        val props = resource("OperationsDashboard", "AWS::CloudWatch::Dashboard")
        assertEquals("examspector-operations", props["DashboardName"], "dashboard name")
        val body = props["DashboardBody"].toString()
        listOf("FailedInspectionsAlarm.Arn", "RunnerErrorsAlarm.Arn", "RunnerThrottlesAlarm.Arn", "ApiServerErrorsAlarm.Arn")
            .forEach { assertTrue(it in body, "OperationsDashboard must reference !GetAtt $it") }
        listOf("CompletedInspections", "FailedInspections", "FeatureUnavailableInspections")
            .forEach { assertTrue(it in body, "OperationsDashboard must chart metric $it") }
    }

    private companion object {
        val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+\\.[A-Za-z0-9.-]+")
    }
}
