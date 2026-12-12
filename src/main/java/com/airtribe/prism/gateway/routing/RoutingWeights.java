package com.airtribe.prism.gateway.routing;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Every weight and signal pattern used by {@link Classifier}. Length is a weak
 * positive only; simple-task patterns pull the other way so a long lookup stays fast.
 */
public final class RoutingWeights {

	public static final double REASONING = 0.80;

	public static final double MULTI_PART = 0.35;

	public static final double MATH_CODE = 0.45;

	public static final double DEBUG = 0.70;

	public static final double CONSTRAINT = 0.25;

	public static final double EXPLAIN = 0.30;

	public static final double LENGTH = 0.15;

	public static final double SIMPLE = 0.55;

	/** Net score at or above this is the smart tier. One reasoning signal clears it; length alone does not. */
	public static final double SMART_AT = 0.60;

	/** Length-only baseline: longer than this many characters is called smart. Scores 12/20 on the pack eval. */
	public static final int LENGTH_BASELINE_CHARS = 110;

	/** Original prompt length that may add {@link #LENGTH}, and only when no simple-task signal fired. */
	public static final int LENGTH_WEAK_CHARS = 400;

	/** Prompts at or under this size are classified whole. Longer ones keep the start and the end. */
	public static final int INSTRUCTION_FULL_LIMIT = 360;

	public static final int INSTRUCTION_KEEP = 180;

	public static final List<Signal> SIGNALS = List.of(
			signal("reasoning:prove", "\\bprove\\b", REASONING),
			signal("reasoning:derive", "\\bderive\\b", REASONING),
			signal("reasoning:design", "\\bdesign\\b|\\bdraft\\b|\\barchitect\\b", REASONING),
			signal("reasoning:compare", "\\bcompare\\b", REASONING),
			signal("reasoning:justify", "\\bjustify\\b|\\bjustification\\b", REASONING),
			signal("reasoning:estimate", "\\bestimate\\b|show your reasoning", REASONING),
			signal("reasoning:tradeoff", "trade-offs|tradeoffs|trade-off", REASONING),
			signal("reasoning:why", "why\\s+(does|can|do|would|is|are)\\b", REASONING),
			signal("multi-part", "give\\s+(two|three|four|five|\\d+)|\\bin order\\b|including how|\\band how\\b", MULTI_PART),
			signal("math-code", "\\balgorithm\\b|\\bfunction\\b|O\\s*\\(|\\birrational\\b|\\bquorum\\b|network partition|\\bschema\\b|\\banomaly\\b", MATH_CODE),
			signal("debug", "p95|p99|\\blatency\\b|after a deploy|most likely causes", DEBUG),
			signal("constraint", "without changing|better than|zero-downtime|\\bmust\\b", CONSTRAINT),
			signal("explain", "\\bexplain\\b", EXPLAIN),
			signal("simple:translate", "\\btranslate\\b|\\btranslation\\b", -SIMPLE),
			signal("simple:convert", "\\bconvert\\b", -SIMPLE),
			signal("simple:extract", "\\bextract\\b|what is the timestamp|\\btimestamp of\\b", -SIMPLE),
			signal("simple:lookup", "\\blookup\\b|\\bwho is\\b", -SIMPLE),
			signal("simple:rewrite", "\\brewrite\\b|\\brephrase\\b", -SIMPLE));

	private RoutingWeights() {
	}

	private static Signal signal(String name, String regex, double weight) {
		return new Signal(name, Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE), weight);
	}

	public record Signal(String name, Pattern pattern, double weight) {

		public boolean matches(String text) {
			return pattern.matcher(text).find();
		}

	}

}
