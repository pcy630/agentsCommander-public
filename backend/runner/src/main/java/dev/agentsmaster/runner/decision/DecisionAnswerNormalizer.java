package dev.agentsmaster.runner.decision;

import dev.agentsmaster.adapter_api.ErrorCode;
import dev.agentsmaster.persistence.DecisionRepository;
import dev.agentsmaster.persistence.RepositoryException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Turns one public answer into the single canonical answer the drivers encode (design §5.1).
 *
 * <p>The console says <em>which</em> option it picked; it never says what the agent should receive. That
 * translation lives here because only the stored row knows which options the native request actually
 * offered: an option id the agent never offered cannot be invented by a client, a question may not be
 * skipped, and free text is only an answer where the agent allowed it.
 *
 * <p>Two answer shapes exist and neither is a bare string:
 *
 * <ul>
 *   <li>{@code {"optionId":"..."}} for a permission request;</li>
 *   <li>{@code {"answers":{"<questionId>":{"optionId":"..."}|{"text":"..."}}}} for a form, with the key set
 *       exactly equal to the question ids.</li>
 * </ul>
 *
 * <p>The canonical output is total: {@code {"kind":"permission","optionId":...}} or
 * {@code {"kind":"questions","answers":{"<questionId>":["<label or text>"]}}}. A question is single-choice
 * or free text in this product, so every array holds exactly one element — the array is the native shape,
 * not a multi-select promise.
 *
 * <p>Rows that predate V25 ({@code questions = []}) keep their historical single-question encoding
 * instead of being upgraded from a flattened option list, which would fabricate a form the agent never
 * asked.
 */
public final class DecisionAnswerNormalizer {

    public static final String KIND_PERMISSION = "permission";
    public static final String KIND_QUESTIONS = "questions";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private DecisionAnswerNormalizer() {}

    /**
     * @throws RepositoryException {@code INVALID_REQUEST} for any answer that is not exactly one valid
     *                             choice per question
     */
    public static JsonNode normalize(DecisionRepository.Decision decision, JsonNode input) {
        if (decision == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (input == null || !input.isObject()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        List<Question> questions = questions(decision.questions());
        if (!questions.isEmpty()) return form(questions, input);
        return legacy(decision, input);
    }

    /** The complete form: every question answered once, nothing missing and nothing extra. */
    private static JsonNode form(List<Question> questions, JsonNode input) {
        JsonNode submitted = input.get("answers");
        if (submitted == null || !submitted.isObject())
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        Set<String> expected = new LinkedHashSet<>();
        for (Question question : questions) expected.add(question.id());
        Set<String> actual = new LinkedHashSet<>();
        for (var property : submitted.properties()) actual.add(property.getKey());
        if (!expected.equals(actual)) throw new RepositoryException(ErrorCode.INVALID_REQUEST);

        ObjectNode answers = JSON.createObjectNode();
        for (Question question : questions) {
            JsonNode value = submitted.get(question.id());
            if (value == null || !value.isObject())
                throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            boolean option = value.has("optionId");
            boolean text = value.has("text");
            if (option == text) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            String chosen = option ? optionId(question, text(value, "optionId")) : freeText(question, text(value, "text"));
            answers.putArray(question.id()).add(chosen);
        }
        return JSON.createObjectNode().put("kind", KIND_QUESTIONS).set("answers", answers);
    }

    private static String optionId(Question question, String optionId) {
        if (optionId == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String label = question.labelOf(optionId);
        if (label == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return label;
    }

    /** Text is accepted only where the agent allowed it, and a blank answer is not an answer. */
    private static String freeText(Question question, String value) {
        if (!question.allowText()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        if (value == null || value.isBlank()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return value;
    }

    /**
     * A row without a stored form keeps its historical meaning.
     *
     * <p>A permission request is the one shape this product still answers by option id, so it is named
     * explicitly; everything else stays byte-compatible with what pre-V25 rows were answered with.
     */
    private static JsonNode legacy(DecisionRepository.Decision decision, JsonNode input) {
        List<Option> options = options(decision.options());
        String requested = text(input, "optionId");
        if (requested == null) requested = text(input, "id");
        if (requested == null) requested = text(input, "answer");
        if (requested != null) {
            if (!options.isEmpty()) {
                String chosen = requested;
                if (options.stream().noneMatch(option -> chosen.equals(option.id())))
                    throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            }
            if (KIND_PERMISSION.equals(decision.kind()))
                return JSON.createObjectNode().put("kind", KIND_PERMISSION).put("optionId", requested);
            return JSON.createObjectNode().put("optionId", requested);
        }
        // A permission without offered options is not a free-text question: it cannot be answered at all.
        if (KIND_PERMISSION.equals(decision.kind()) || !options.isEmpty())
            throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        String free = text(input, "text");
        if (free == null || free.isBlank()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
        return JSON.createObjectNode().put("text", free);
    }

    /** One stored question, reduced to what validation needs. */
    private record Question(String id, List<Option> options, boolean allowText) {
        String labelOf(String optionId) {
            for (Option option : options) if (option.id().equals(optionId)) return option.label();
            return null;
        }
    }

    private record Option(String id, String label) {}

    /**
     * The stored form, or an empty list when the row has none.
     *
     * <p>A form that is present but unusable (no ids, duplicate ids, an option without a label to send
     * back) is a refusal rather than a partial answer: truncating a question would present a different
     * form to the user than the agent asked.
     */
    private static List<Question> questions(JsonNode stored) {
        if (stored == null || !stored.isArray() || stored.isEmpty()) return List.of();
        List<Question> questions = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode entry : stored) {
            if (!entry.isObject()) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            String id = text(entry, "id");
            if (id == null || !ids.add(id)) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            List<Option> options = options(entry.get("options"));
            for (Option option : options)
                if (option.label() == null) throw new RepositoryException(ErrorCode.INVALID_REQUEST);
            boolean allowText = entry.path("allowText").asBoolean(false) || options.isEmpty();
            questions.add(new Question(id, options, allowText));
        }
        return List.copyOf(questions);
    }

    private static List<Option> options(JsonNode stored) {
        if (stored == null || !stored.isArray()) return List.of();
        List<Option> options = new ArrayList<>();
        for (JsonNode entry : stored) {
            if (!entry.isObject()) continue;
            String id = text(entry, "id");
            if (id == null) continue;
            options.add(new Option(id, text(entry, "label")));
        }
        return List.copyOf(options);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isString() && !value.asString().isBlank() ? value.asString() : null;
    }
}
