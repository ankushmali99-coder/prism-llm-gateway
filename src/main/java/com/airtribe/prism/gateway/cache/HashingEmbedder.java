package com.airtribe.prism.gateway.cache;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic offline embedder. Word unigrams and character trigrams are hashed into a
 * fixed bag so an identical string has cosine 1. Paraphrases with little word overlap stay apart.
 * Dimension 256 is different from the ONNX model so a later swap cannot score a stale vector.
 */
public final class HashingEmbedder implements Embedder {

	static final int DIMENSION = 256;

	private static final Pattern WORDS = Pattern.compile("[a-z0-9']+");

	@Override
	public String name() {
		return "hashing";
	}

	@Override
	public float[] embed(String text) {
		float[] vector = new float[DIMENSION];
		String normalized = text == null ? "" : text.toLowerCase(Locale.ROOT);
		for (String token : tokens(normalized)) {
			long hash = mix(token);
			int bucket = (int) Long.remainderUnsigned(hash, DIMENSION);
			float sign = ((hash >>> 17) & 1L) == 0L ? 1f : -1f;
			vector[bucket] += sign;
		}
		return Vectors.l2(vector);
	}

	private static List<String> tokens(String text) {
		List<String> tokens = new ArrayList<>();
		Matcher matcher = WORDS.matcher(text);
		while (matcher.find()) {
			tokens.add(matcher.group());
		}
		String letters = text.replaceAll("[^a-z0-9]", "");
		for (int i = 0; i + 3 <= letters.length(); i++) {
			tokens.add("#" + letters.substring(i, i + 3));
		}
		if (tokens.isEmpty()) {
			tokens.add("");
		}
		return tokens;
	}

	private static long mix(String token) {
		byte[] bytes = token.getBytes(StandardCharsets.UTF_8);
		long hash = 0xcbf29ce484222325L;
		for (byte value : bytes) {
			hash ^= value & 0xffL;
			hash *= 0x100000001b3L;
		}
		return hash;
	}

}
