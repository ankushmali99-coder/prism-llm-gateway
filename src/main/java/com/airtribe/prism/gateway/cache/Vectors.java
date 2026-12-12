package com.airtribe.prism.gateway.cache;

final class Vectors {

	private Vectors() {
	}

	static float[] l2(float[] vector) {
		double sum = 0;
		for (float value : vector) {
			sum += (double) value * value;
		}
		if (sum == 0) {
			vector[0] = 1f;
			return vector;
		}
		float norm = (float) Math.sqrt(sum);
		for (int i = 0; i < vector.length; i++) {
			vector[i] /= norm;
		}
		return vector;
	}

	static double dot(float[] left, float[] right) {
		if (left == null || right == null || left.length == 0 || left.length != right.length) {
			return Double.NaN;
		}
		double sum = 0;
		for (int i = 0; i < left.length; i++) {
			sum += (double) left[i] * right[i];
		}
		return sum;
	}

}
