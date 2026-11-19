package nl.vintik.questiondoctor.infra.aws.review

import nl.vintik.questiondoctor.domain.model.DifficultyLevel
import nl.vintik.questiondoctor.domain.model.ExamContext
import nl.vintik.questiondoctor.domain.model.QuestionFormat
import nl.vintik.questiondoctor.domain.model.QuestionOption
import nl.vintik.questiondoctor.domain.model.QuestionUnderReview
import nl.vintik.questiondoctor.domain.model.ReviewDimension
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Unit tests for [PromptBuilderService.render] — content rendering and the omit-don't-default rule.
 *
 * These are deterministic, no-model structural checks (bottom of the testing pyramid): they assert
 * what the builder threads into each per-dimension template without ever calling Bedrock. They cover:
 *
 *  1. every option is rendered with its id, text, `correct: true/false` flag and
 *     explanation-when-present (Req 2.10);
 *  2. the question format (MULTIPLE_CHOICE / MULTIPLE_RESPONSE) is rendered (Req 2.10);
 *  3. supplied [ExamContext] fields appear in the right per-dimension prompts — exam name/code/target
 *     difficulty in difficulty & style, style guidelines in style, objective in the objective prompt
 *     (Req 3.1, 3.4, 5.1);
 *  4. omit, do not default — an unsupplied context field leaves no empty label line (e.g. no
 *     "Exam name:" with a blank value) in the rendered output (Req 3.1).
 *
 * Validates: Requirements 2.10, 3.1, 3.4, 5.1.
 */
class PromptRenderingContentTest {

    private val builder = PromptBuilderService(maxReferenceEntries = 20)

    private val optionWithExplanation = QuestionOption(
        id = "A",
        text = "Amazon Bedrock",
        isCorrect = true,
        explanation = "Managed foundation-model service.",
    )
    private val optionWithoutExplanation = QuestionOption(
        id = "B",
        text = "Amazon Comprehend",
        isCorrect = false,
        explanation = null,
    )

    private fun question(
        format: QuestionFormat = QuestionFormat.MULTIPLE_CHOICE,
        examContext: ExamContext? = null,
    ) = QuestionUnderReview(
        stem = "Which service runs foundation models?",
        options = listOf(optionWithExplanation, optionWithoutExplanation),
        format = format,
        examContext = examContext,
    )

    private val fullContext = ExamContext(
        examName = "AWS Certified AI Practitioner",
        examCode = "AIF-C01",
        targetDifficulty = DifficultyLevel.FOUNDATIONAL,
        objective = "Identify managed AI/ML services on AWS",
        styleGuidelines = "Scenario-based, single best answer, no trick wording.",
        referenceMaterial = emptyList(),
    )

    // --- Options rendering (Req 2.10) ------------------------------------------------------------

    @Test
    fun `every option is rendered with id, text and correctness flag`() {
        val user = builder.render(ReviewDimension.FACTUAL_CORRECTNESS, question()).user

        // Correct option: id, text, and correct: true.
        assertTrue(user.contains("A"), "option id A must be rendered")
        assertTrue(user.contains("Amazon Bedrock"), "option text must be rendered")
        assertTrue(user.contains("correct: true"), "the correct option must carry correct: true")

        // Incorrect option: id, text, and correct: false.
        assertTrue(user.contains("B"), "option id B must be rendered")
        assertTrue(user.contains("Amazon Comprehend"), "option text must be rendered")
        assertTrue(user.contains("correct: false"), "the wrong option must carry correct: false")
    }

    @Test
    fun `option explanation is rendered when present`() {
        val user = builder.render(ReviewDimension.FACTUAL_CORRECTNESS, question()).user

        assertTrue(
            user.contains("Managed foundation-model service."),
            "an option's explanation must be rendered when supplied",
        )
    }

    @Test
    fun `option without explanation renders no explanation label for it`() {
        val user = builder.render(ReviewDimension.FACTUAL_CORRECTNESS, question()).user

        // Options are rendered one per line as "- id: … | correct: … | text: …" with an optional
        // "| explanation: …" segment. Exactly one of the two options carries an explanation, so the
        // per-option explanation segment must appear exactly once. (The shared output-schema fragment
        // also mentions "explanation" as a field description, so match the option segment specifically.)
        val optionExplanationSegments = Regex("\\| explanation: ").findAll(user).count()
        assertTrue(
            optionExplanationSegments == 1,
            "only the option with an explanation should render a '| explanation:' segment, found $optionExplanationSegments",
        )
    }

    // --- Format rendering (Req 2.10) -------------------------------------------------------------

    @Test
    fun `multiple-choice format is rendered`() {
        val user = builder.render(
            ReviewDimension.FACTUAL_CORRECTNESS,
            question(format = QuestionFormat.MULTIPLE_CHOICE),
        ).user

        assertTrue(user.contains("MULTIPLE_CHOICE"), "the MULTIPLE_CHOICE format must be rendered")
    }

    @Test
    fun `multiple-response format is rendered`() {
        val user = builder.render(
            ReviewDimension.FACTUAL_CORRECTNESS,
            question(format = QuestionFormat.MULTIPLE_RESPONSE),
        ).user

        assertTrue(user.contains("MULTIPLE_RESPONSE"), "the MULTIPLE_RESPONSE format must be rendered")
    }

    // --- Supplied context fields appear in the right prompts (Req 3.1, 3.4, 5.1) -----------------

    @Test
    fun `difficulty prompt renders supplied exam name, code and target difficulty`() {
        val user = builder.render(
            ReviewDimension.DIFFICULTY_APPROPRIATENESS,
            question(examContext = fullContext),
        ).user

        assertTrue(user.contains("AWS Certified AI Practitioner"), "exam name must appear")
        assertTrue(user.contains("AIF-C01"), "exam code must appear")
        assertTrue(user.contains("FOUNDATIONAL"), "target difficulty must appear")
    }

    @Test
    fun `style prompt renders supplied exam context and style guidelines`() {
        val user = builder.render(
            ReviewDimension.EXAM_STYLE_ALIGNMENT,
            question(examContext = fullContext),
        ).user

        assertTrue(user.contains("AWS Certified AI Practitioner"), "exam name must appear in style prompt")
        assertTrue(user.contains("AIF-C01"), "exam code must appear in style prompt")
        assertTrue(user.contains("FOUNDATIONAL"), "target difficulty must appear in style prompt")
        assertTrue(
            user.contains("Scenario-based, single best answer, no trick wording."),
            "supplied style guidelines must appear in the style prompt",
        )
    }

    @Test
    fun `objective prompt renders the supplied objective`() {
        val user = builder.render(
            ReviewDimension.LEARNING_OBJECTIVE_ALIGNMENT,
            question(examContext = fullContext),
        ).user

        assertTrue(
            user.contains("Identify managed AI/ML services on AWS"),
            "the supplied objective must appear in the objective prompt",
        )
    }

    // --- Omit, do not default (Req 3.1) ----------------------------------------------------------

    @Test
    fun `unsupplied exam context produces no empty label lines in difficulty prompt`() {
        val user = builder.render(
            ReviewDimension.DIFFICULTY_APPROPRIATENESS,
            question(examContext = null),
        ).user

        assertNoEmptyLabelLine(user, "Exam name")
        assertNoEmptyLabelLine(user, "Exam code")
        assertNoEmptyLabelLine(user, "Target difficulty")
    }

    @Test
    fun `partially supplied context omits only the unsupplied fields`() {
        val partial = ExamContext(
            examName = "AWS Certified AI Practitioner",
            examCode = null,
            targetDifficulty = null,
        )

        val user = builder.render(
            ReviewDimension.DIFFICULTY_APPROPRIATENESS,
            question(examContext = partial),
        ).user

        // Supplied field is present as a labelled line.
        assertTrue(user.contains("Exam name: AWS Certified AI Practitioner"), "supplied exam name must render")
        // Unsupplied fields leave no empty label line.
        assertNoEmptyLabelLine(user, "Exam code")
        assertNoEmptyLabelLine(user, "Target difficulty")
    }

    @Test
    fun `unsupplied style guidelines leave no blank placeholder marker`() {
        val user = builder.render(
            ReviewDimension.EXAM_STYLE_ALIGNMENT,
            question(examContext = ExamContext(examName = "AWS Certified AI Practitioner")),
        ).user

        // The raw placeholder must never leak through unrendered.
        assertFalse(user.contains("{{STYLE_GUIDELINES}}"), "the style-guidelines placeholder must be substituted")
        // No dangling style-guidelines label with an empty value.
        assertNoEmptyLabelLine(user, "Style guidelines")
    }

    @Test
    fun `no raw placeholders survive rendering`() {
        val user = builder.render(
            ReviewDimension.DIFFICULTY_APPROPRIATENESS,
            question(examContext = null),
        ).user

        assertFalse(
            user.contains("{{") || user.contains("}}"),
            "no {{PLACEHOLDER}} token may survive rendering",
        )
    }

    /**
     * Assert that [label] never appears followed only by blank/end — i.e. no "Label:" line with an
     * empty value. A supplied value ("Label: something") is allowed.
     */
    private fun assertNoEmptyLabelLine(rendered: String, label: String) {
        val emptyLabel = rendered.lines().any { line ->
            val trimmed = line.trim()
            trimmed == "$label:" || trimmed == label
        }
        assertFalse(emptyLabel, "no empty '$label:' label line should be emitted when the field is unsupplied")
    }
}
