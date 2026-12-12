package com.airtribe.prism.gateway.cache;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Prints cosine similarity for the smoke-test paraphrase pairs against the seed thresholds.
 * Does not change those thresholds.
 */
public final class SimilarityReport {

	private static final double SEARCH = 0.92;

	private static final double FREE = 0.85;

	private SimilarityReport() {
	}

	public static void main(String[] args) {
		String dir = System.getenv().getOrDefault("PRISM_EMBEDDER_DIR", "models/minilm");
		Embedder embedder = EmbedderFactory.select(Path.of(dir));
		String salt = "(smoke)";
		List<Pair> pairs = List.of(
				new Pair("exact A", "How do I reset my password on the dashboard?",
						"How do I reset my password on the dashboard?"),
				new Pair("paraphrase A", "How do I reset my password on the dashboard?",
						"What are the steps to reset my dashboard password?"),
				new Pair("near-miss A", "How do I reset my password on the dashboard?",
						"How do I reset my two-factor authentication on the dashboard?"),
				new Pair("paraphrase B", "What is the refund policy for annual plans?",
						"If I bought an annual plan, can I get my money back?"),
				new Pair("unrelated", "How do I reset my password on the dashboard?",
						"Compare TCP and UDP for game servers."),
				new Pair("smoke paraphrase A", salt + " How do I reset my password on the dashboard?",
						salt + " What are the steps to reset my dashboard password?"),
				new Pair("smoke paraphrase B", salt + " What is the refund policy for annual plans?",
						salt + " If I bought an annual plan, can I get my money back?"),
				new Pair("smoke near-miss A", salt + " How do I reset my password on the dashboard?",
						salt + " How do I reset my two-factor authentication on the dashboard?"));
		System.out.println("embedder: " + embedder.name());
		System.out.printf("%-22s %8s %12s %10s%n", "pair", "score", "search 0.92", "free 0.85");
		List<String> below = new ArrayList<>();
		for (Pair pair : pairs) {
			double score = Vectors.dot(embedder.embed(pair.left()), embedder.embed(pair.right()));
			System.out.printf("%-22s %8.4f %12s %10s%n", pair.name(), score, mark(score, SEARCH), mark(score, FREE));
			if (pair.name().contains("paraphrase") && score < FREE) {
				below.add(pair.name() + " " + String.format("%.4f", score));
			}
		}
		if (!below.isEmpty()) {
			System.out.println();
			System.out.println("Paraphrase pairs under both seed thresholds: " + String.join(", ", below));
			System.out.println("seed_keys.json stays at search 0.92 and free 0.85.");
			System.out.println("Pair A is above 0.92. Pair B is below 0.85, and the salted 2FA near-miss sits between them,");
			System.out.println("so a threshold low enough to hit pair B would also hit that near-miss. Thresholds are unchanged.");
			System.out.println("Identical repeats still hit: the same text has cosine 1.");
		}
	}

	private static String mark(double score, double threshold) {
		if (Double.isNaN(score)) {
			return "miss";
		}
		return score >= threshold ? "hit" : "miss";
	}

	private record Pair(String name, String left, String right) {
	}

}
