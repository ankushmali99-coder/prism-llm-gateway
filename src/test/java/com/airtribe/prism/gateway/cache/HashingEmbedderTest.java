package com.airtribe.prism.gateway.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class HashingEmbedderTest {

	@Test
	void identicalTextIsUnitLengthAndCosineOne() {
		HashingEmbedder embedder = new HashingEmbedder();
		float[] left = embedder.embed("How do I reset my password on the dashboard?");
		float[] right = embedder.embed("How do I reset my password on the dashboard?");
		assertThat(left).hasSize(HashingEmbedder.DIMENSION);
		assertThat(Vectors.dot(left, right)).isCloseTo(1.0, within(1e-5));
		double norm = 0;
		for (float value : left) {
			norm += (double) value * value;
		}
		assertThat(Math.sqrt(norm)).isCloseTo(1.0, within(1e-5));
	}

	@Test
	void differentDimensionIsNotAScore() {
		assertThat(Double.isNaN(Vectors.dot(new float[] { 1f, 0f }, new float[] { 1f }))).isTrue();
	}

}
