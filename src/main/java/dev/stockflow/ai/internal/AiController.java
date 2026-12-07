package dev.stockflow.ai.internal;

import dev.stockflow.ai.DataAnswer;
import dev.stockflow.ai.DataQuestions;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ai")
class AiController {

	private final DataQuestions questions;

	AiController(DataQuestions questions) {
		this.questions = questions;
	}

	record Question(@NotBlank @Size(max = DataQuestions.MAX_QUESTION_LENGTH) String question) {
	}

	/** Answers a question about orders, stock or sales; the response includes the SQL that was run. */
	@PostMapping("/questions")
	DataAnswer ask(@Valid @RequestBody Question body) {
		return questions.ask(body.question());
	}
}
