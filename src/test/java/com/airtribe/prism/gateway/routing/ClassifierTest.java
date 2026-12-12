package com.airtribe.prism.gateway.routing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class ClassifierTest {

	private final Classifier classifier = new Classifier();

	@Test
	void shortProofIsSmartAndLongLookupStaysFast() {
		Decision proof = classifier.classify("Prove that the square root of 2 is irrational.");
		assertThat(proof.tier()).isEqualTo("smart");
		assertThat(proof.reason()).contains("reasoning:prove");

		Decision lookup = classifier.classify(
				"Here is our on-call roster for the next two weeks: Monday - Priya, Tuesday - Chen. Who is on call this Thursday?");
		assertThat(lookup.tier()).isEqualTo("fast");
		assertThat(lookup.reason()).contains("simple:lookup");
	}

	@Test
	void emptyMessagesStayFastAndAssistantTextDoesNotEscalate() {
		assertThat(classifier.classifyMessages(List.of()).tier()).isEqualTo("fast");
		assertThat(classifier.classifyMessages(List.of()).score()).isEqualTo(0.0);
		Decision thanks = classifier.classifyMessages(List.of(
				new Classifier.Turn("user", "Prove that the square root of 2 is irrational."),
				new Classifier.Turn("assistant", "A full proof follows."),
				new Classifier.Turn("user", "thanks")));
		assertThat(thanks.tier()).isEqualTo("fast");
		assertThat(thanks.reason()).isEqualTo("no-signal");
	}

	@Test
	void extractInstructionDropsTheMiddle() {
		String middle = "MIDDLETOKEN";
		String prompt = "START " + "x".repeat(400) + middle + "y".repeat(400) + " ENDQUESTION";
		String instruction = classifier.extractInstruction(prompt);
		assertThat(instruction).contains("START");
		assertThat(instruction).contains("ENDQUESTION");
		assertThat(instruction).doesNotContain(middle);
	}

	@Test
	void classifierBeatsTheLengthBaselineOnEvalAndHeldOut() throws Exception {
		RoutingEval.Report eval = RoutingEval.score(classifier, RoutingEval.read("data/routing_eval.jsonl"));
		RoutingEval.Report held = RoutingEval.score(classifier, RoutingEval.read("routing/heldout.jsonl"));
		assertThat(eval.classifierCorrect()).isGreaterThan(eval.baselineCorrect());
		assertThat(held.classifierCorrect()).isGreaterThan(held.baselineCorrect());
	}

}
