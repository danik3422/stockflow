package dev.stockflow.ai.internal;

import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import dev.stockflow.ai.AssistantUnavailableException;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/**
 * The only place that talks to the model.
 * <ul>
 * <li>Messages are sent as they are, never through a prompt template, so braces in a question or in
 * data cannot be mistaken for placeholders.</li>
 * <li>A local model answers a few requests at a time; further callers wait briefly and then get
 * "unavailable" instead of piling up on request threads.</li>
 * <li>Only failures to reach the model count as "unavailable"; anything else is a bug and is not
 * disguised as one.</li>
 * </ul>
 */
@Component
class LanguageModel {

	private static final long QUEUE_WAIT_SECONDS = 5;

	private final ChatModel chat;
	private final Semaphore slots;

	LanguageModel(ChatModel chat, AiProperties properties) {
		this.chat = chat;
		this.slots = new Semaphore(properties.maxConcurrentRequests(), true);
	}

	/**
	 * @return the model's reply, empty if it said nothing
	 * @throws AssistantUnavailableException if the model cannot be reached or is busy
	 */
	String complete(String instructions, String input) {
		acquireSlot();
		try {
			var response = chat.call(new Prompt(List.of(new SystemMessage(instructions), new UserMessage(input))));
			var result = response == null ? null : response.getResult();
			var text = result == null ? null : result.getOutput().getText();
			return text == null ? "" : text;
		}
		catch (RestClientException | TransientAiException | NonTransientAiException e) {
			throw new AssistantUnavailableException(e);
		}
		finally {
			slots.release();
		}
	}

	private void acquireSlot() {
		try {
			if (!slots.tryAcquire(QUEUE_WAIT_SECONDS, TimeUnit.SECONDS)) {
				throw new AssistantUnavailableException(new IllegalStateException("All model slots are busy"));
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AssistantUnavailableException(e);
		}
	}
}
