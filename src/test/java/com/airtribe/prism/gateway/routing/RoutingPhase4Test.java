package com.airtribe.prism.gateway.routing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class RoutingPhase4Test {

	private final Classifier classifier = new Classifier();

	@Test
	void heldOutSimpleAndComplexPromptsMatchTheirLabels() throws Exception {
		List<RoutingEval.Scored> cases = RoutingEval.score(classifier, RoutingEval.read("routing/heldout.jsonl")).cases();
		assertThat(cases).isNotEmpty();
		for (RoutingEval.Scored scored : cases) {
			assertThat(scored.predicted()).as(scored.id() + " " + scored.note()).isEqualTo(scored.expected());
		}
		assertThat(cases.stream().filter(item -> "fast".equals(item.expected())).count()).isGreaterThan(0);
		assertThat(cases.stream().filter(item -> "smart".equals(item.expected())).count()).isGreaterThan(0);
	}

	@Test
	void trapCasesAreClassifiedCorrectlyAndBeatTheLengthBaseline() throws Exception {
		RoutingEval.Report eval = RoutingEval.score(classifier, RoutingEval.read("data/routing_eval.jsonl"));
		assertThat(eval.classifierCorrect()).isGreaterThan(eval.baselineCorrect());
		assertThat(eval.trapCount()).isGreaterThan(0);
		assertThat(eval.trapClassifier()).isEqualTo(eval.trapCount());
		for (RoutingEval.Scored scored : eval.cases()) {
			if (scored.trap()) {
				assertThat(scored.predicted()).as(scored.id() + " " + scored.note()).isEqualTo(scored.expected());
			}
		}
	}

}
