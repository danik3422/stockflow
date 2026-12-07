package dev.stockflow;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Stands in for the language model in tests: replies with scripted answers in order and records
 * every prompt, so tests are fast, deterministic and need no Ollama.
 */
public class ScriptedChatModel implements ChatModel {

	private final Deque<Object> replies = new ArrayDeque<>();
	private final List<Prompt> prompts = new ArrayList<>();

	/** Queues answers; a {@link RuntimeException} is thrown instead of answering. */
	public synchronized ScriptedChatModel willReply(Object... answers) {
		replies.addAll(List.of(answers));
		return this;
	}

	public synchronized List<Prompt> prompts() {
		return List.copyOf(prompts);
	}

	/** Clears everything; fails if scripted replies were left unused, i.e. the code asked less than expected. */
	public synchronized void verifyAndReset() {
		var unused = List.copyOf(replies);
		replies.clear();
		prompts.clear();
		if (!unused.isEmpty()) {
			throw new AssertionError("Scripted replies were never requested: " + unused);
		}
	}

	@Override
	public synchronized ChatResponse call(Prompt prompt) {
		prompts.add(prompt);
		var reply = replies.poll();
		if (reply == null) {
			throw new IllegalStateException("No scripted reply left for: " + prompt.getUserMessage().getText());
		}
		if (reply instanceof RuntimeException failure) {
			throw failure;
		}
		return new ChatResponse(List.of(new Generation(new AssistantMessage(reply.toString()))));
	}
}
