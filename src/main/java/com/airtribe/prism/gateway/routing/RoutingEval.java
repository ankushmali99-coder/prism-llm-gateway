package com.airtribe.prism.gateway.routing;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Prints classifier accuracy against the length-only baseline. Exits non-zero when the
 * classifier does not beat that baseline on data/routing_eval.jsonl.
 */
public final class RoutingEval {

	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private RoutingEval() {
	}

	public static void main(String[] args) throws Exception {
		Classifier classifier = new Classifier();
		List<Case> eval = read("data/routing_eval.jsonl");
		List<Case> heldOut = read("routing/heldout.jsonl");
		Report evalReport = score(classifier, eval);
		Report heldReport = score(classifier, heldOut);
		printSet("eval", evalReport);
		printSet("held-out", heldReport);
		boolean pass = evalReport.classifierCorrect > evalReport.baselineCorrect;
		System.out.println(pass ? "PASS" : "FAIL");
		if (!pass) {
			System.exit(1);
		}
	}

	private static void printSet(String label, Report report) {
		System.out.println("== " + label + " ==");
		System.out.printf("classifier %d/%d (%.1f%%)%n", report.classifierCorrect, report.cases.size(), report.classifierRate() * 100);
		System.out.printf("length baseline %d/%d (%.1f%%)%n", report.baselineCorrect, report.cases.size(), report.baselineRate() * 100);
		System.out.printf("trap-only classifier %d/%d (%.1f%%)  baseline %d/%d%n",
				report.trapClassifier, report.trapCount, report.trapRate() * 100, report.trapBaseline, report.trapCount);
		for (Scored scored : report.cases) {
			String mark = scored.classifierOk ? "OK" : "MISS";
			System.out.printf("%s expected=%s predicted=%s baseline=%s score=%.2f %s reason=%s%n",
					scored.id, scored.expected, scored.predicted, scored.baseline, scored.score, mark, scored.reason);
		}
		System.out.println("-- traps --");
		for (Scored scored : report.cases) {
			if (!scored.trap) {
				continue;
			}
			String mark = scored.classifierOk ? "OK" : "MISS";
			System.out.printf("%s expected=%s predicted=%s %s (%s)%n", scored.id, scored.expected, scored.predicted, mark, scored.note);
		}
		System.out.println();
	}

	static Report score(Classifier classifier, List<Case> cases) {
		List<Scored> scored = new ArrayList<>();
		int classifierCorrect = 0;
		int baselineCorrect = 0;
		int trapClassifier = 0;
		int trapBaseline = 0;
		int trapCount = 0;
		for (Case item : cases) {
			Decision decision = classifier.classify(item.prompt);
			String baseline = classifier.lengthOnlyBaseline(item.prompt);
			boolean classifierOk = item.expected.equals(decision.tier());
			boolean baselineOk = item.expected.equals(baseline);
			if (classifierOk) {
				classifierCorrect++;
			}
			if (baselineOk) {
				baselineCorrect++;
			}
			if (item.trap) {
				trapCount++;
				if (classifierOk) {
					trapClassifier++;
				}
				if (baselineOk) {
					trapBaseline++;
				}
			}
			scored.add(new Scored(item.id, item.note, item.trap, item.expected, decision.tier(), baseline, decision.score(),
					decision.reason(), classifierOk));
		}
		return new Report(scored, classifierCorrect, baselineCorrect, trapClassifier, trapBaseline, trapCount);
	}

	static List<Case> read(String classpath) throws Exception {
		InputStream in = RoutingEval.class.getClassLoader().getResourceAsStream(classpath);
		if (in == null) {
			throw new IllegalStateException("Missing " + classpath);
		}
		List<Case> cases = new ArrayList<>();
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (line.isBlank()) {
					continue;
				}
				JsonNode node = MAPPER.readTree(line);
				String note = node.path("note").asString("");
				cases.add(new Case(node.path("id").asString(""), note, note.toLowerCase().contains("trap"),
						node.path("expected_tier").asString(""), node.path("prompt").asString("")));
			}
		}
		return cases;
	}

	record Case(String id, String note, boolean trap, String expected, String prompt) {
	}

	record Scored(String id, String note, boolean trap, String expected, String predicted, String baseline, double score,
			String reason, boolean classifierOk) {
	}

	record Report(List<Scored> cases, int classifierCorrect, int baselineCorrect, int trapClassifier, int trapBaseline,
			int trapCount) {

		double classifierRate() {
			return rate(classifierCorrect, cases.size());
		}

		double baselineRate() {
			return rate(baselineCorrect, cases.size());
		}

		double trapRate() {
			return rate(trapClassifier, trapCount);
		}

		private static double rate(int correct, int total) {
			return total == 0 ? 0 : (double) correct / total;
		}

	}

}
