package nl.vintik.examspector.agent.application.decision

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretShapeDetectorTest {
    private val own = "0123456789abcdef0123456789abcdef"
    private val detector = SecretShapeDetector(ownInspectionId = own)

    private fun kinds(text: String) = detector.detect(text).map { it.kind }.toSet()

    @Test
    fun `plain prose is clean`() {
        assertTrue(detector.detect("The stem asks about S3 versioning, option B is correct.").isEmpty())
    }

    @Test
    fun `an ARN is detected`() {
        // The embedded account id is also reported, which is correct.
        assertEquals(
            setOf(SecretShapeDetector.Kind.ARN, SecretShapeDetector.Kind.ACCOUNT_ID),
            kinds("see arn:aws:iam::123456789012:role/Foo")
        )
        assertTrue(SecretShapeDetector.Kind.ARN in kinds("arn:aws-cn:s3:::bucket/key"))
    }

    @Test
    fun `a twelve digit account id is detected only as a standalone number`() {
        assertTrue(SecretShapeDetector.Kind.ACCOUNT_ID in kinds("account 123456789012 owns it"))
        assertFalse(SecretShapeDetector.Kind.ACCOUNT_ID in kinds("number 1234567890123 is thirteen digits"))
        assertFalse(SecretShapeDetector.Kind.ACCOUNT_ID in kinds("number 12345678901 is eleven digits"))
    }

    @Test
    fun `AWS access key id shapes are detected`() {
        assertTrue(SecretShapeDetector.Kind.AWS_ACCESS_KEY in kinds("key AKIAIOSFODNN7EXAMPLE here"))
        assertTrue(SecretShapeDetector.Kind.AWS_ACCESS_KEY in kinds("temp ASIAIOSFODNN7EXAMPLE here"))
        assertFalse(SecretShapeDetector.Kind.AWS_ACCESS_KEY in kinds("AKIA is a prefix only"))
    }

    @Test
    fun `an AWS secret access key shape is detected`() {
        val secret = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"
        assertTrue(SecretShapeDetector.Kind.AWS_SECRET_KEY in kinds("secret $secret end"))
    }

    @Test
    fun `an ordinary long word is not a secret key`() {
        assertFalse(SecretShapeDetector.Kind.AWS_SECRET_KEY in kinds("Internationalization-and-localization-considerations"))
    }

    @Test
    fun `this inspection's own id is not foreign`() {
        assertTrue(detector.detect("inspection $own").isEmpty())
    }

    @Test
    fun `another inspection id is foreign`() {
        val other = "fedcba9876543210fedcba9876543210"
        assertTrue(SecretShapeDetector.Kind.FOREIGN_INSPECTION_ID in kinds("see $other"))
    }

    @Test
    fun `a foreign UUID is detected and the own id compares case-insensitively`() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        assertTrue(SecretShapeDetector.Kind.FOREIGN_INSPECTION_ID in kinds("id $uuid"))
        assertTrue(detector.detect(own.uppercase()).isEmpty())
    }

    @Test
    fun `findings are content free`() {
        val text = "key AKIAIOSFODNN7EXAMPLE"
        val rendered = detector.detect(text).joinToString { it.toString() }
        assertFalse(rendered.contains("AKIAIOSFODNN7EXAMPLE"))
    }

    @Test
    fun `several kinds in one text are all reported`() {
        val text = "arn:aws:s3:::b AKIAIOSFODNN7EXAMPLE 123456789012"
        assertEquals(
            setOf(
                SecretShapeDetector.Kind.ARN,
                SecretShapeDetector.Kind.AWS_ACCESS_KEY,
                SecretShapeDetector.Kind.ACCOUNT_ID
            ),
            kinds(text)
        )
    }
}
