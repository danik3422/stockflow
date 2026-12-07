package dev.stockflow.ai;

/** The language model did not respond (not running, overloaded or timed out). */
public class AssistantUnavailableException extends RuntimeException {

	public AssistantUnavailableException(Throwable cause) {
		super("The AI assistant is not available right now. Try again later.", cause);
	}
}
