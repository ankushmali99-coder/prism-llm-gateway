package com.airtribe.prism.gateway.routing;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

/**
 * Cheap router for the {@code auto} alias. Only the latest user turn is scored.
 * Assistant text is ignored, so a previous proof cannot escalate a follow-up like "thanks".
 */
@Component
public class Classifier {

	public Decision classify(String prompt) {
		if (prompt == null || prompt.isBlank()) {
			return new Decision("fast", 0.0, "no-signal");
		}
		String instruction = extractInstruction(prompt);
		List<String> fired = new ArrayList<>();
		double score = 0;
		boolean simple = false;
		for (RoutingWeights.Signal signal : RoutingWeights.SIGNALS) {
			if (signal.matches(instruction)) {
				fired.add(signal.name());
				score += signal.weight();
				if (signal.weight() < 0) {
					simple = true;
				}
			}
		}
		if (!simple && prompt.length() > RoutingWeights.LENGTH_WEAK_CHARS) {
			fired.add("length");
			score += RoutingWeights.LENGTH;
		}
		if (fired.isEmpty()) {
			return new Decision("fast", 0.0, "no-signal");
		}
		String tier = score >= RoutingWeights.SMART_AT ? "smart" : "fast";
		return new Decision(tier, score, String.join(",", fired));
	}

	public Decision classifyMessages(List<Turn> messages) {
		if (messages == null || messages.isEmpty()) {
			return new Decision("fast", 0.0, "empty-messages");
		}
		String latestUser = null;
		for (Turn turn : messages) {
			if (turn != null && turn.role() != null && "user".equalsIgnoreCase(turn.role())) {
				latestUser = turn.content();
			}
		}
		if (latestUser == null || latestUser.isBlank()) {
			return new Decision("fast", 0.0, "empty-messages");
		}
		return classify(latestUser);
	}

	/**
	 * Keeps the start and the end of a long prompt and drops the middle, so a question
	 * after a pasted roster or log is still visible and the pasted body cannot add signals.
	 */
	public String extractInstruction(String prompt) {
		if (prompt == null) {
			return "";
		}
		String text = prompt.strip();
		if (text.length() <= RoutingWeights.INSTRUCTION_FULL_LIMIT) {
			return text;
		}
		String start = text.substring(0, RoutingWeights.INSTRUCTION_KEEP);
		String end = text.substring(text.length() - RoutingWeights.INSTRUCTION_KEEP);
		return start + "\n…\n" + end;
	}

	public String lengthOnlyBaseline(String prompt) {
		if (prompt == null || prompt.strip().length() <= RoutingWeights.LENGTH_BASELINE_CHARS) {
			return "fast";
		}
		return "smart";
	}

	public record Turn(String role, String content) {
	}

}
