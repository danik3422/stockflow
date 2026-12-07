package dev.stockflow.ai;

/** The model could not produce a safe, working query for the question, even after a retry. */
public class QuestionNotAnswerableException extends RuntimeException {

	public QuestionNotAnswerableException() {
		super("Could not answer this question from the available data. Try rephrasing it.");
	}
}
