package com.airtribe.prism.gateway.cache;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.OrtSession.Result;

/**
 * all-MiniLM-L6-v2 via ONNX Runtime. Mean-pools the token hidden states with the attention
 * mask, then L2-normalizes. The model files are loaded from the gitignored models directory.
 */
public final class OnnxMiniLmEmbedder implements Embedder, AutoCloseable {

	static final int MAX_TOKENS = 256;

	private final HuggingFaceTokenizer tokenizer;

	private final OrtEnvironment environment;

	private final OrtSession session;

	public OnnxMiniLmEmbedder(Path model, Path tokenizer) throws Exception {
		this.tokenizer = HuggingFaceTokenizer.newInstance(tokenizer);
		this.environment = OrtEnvironment.getEnvironment();
		this.session = environment.createSession(model.toString(), new OrtSession.SessionOptions());
	}

	@Override
	public String name() {
		return "onnx-minilm";
	}

	@Override
	public synchronized float[] embed(String text) {
		try {
			Encoding encoding = tokenizer.encode(text == null ? "" : text);
			long[] ids = clip(encoding.getIds());
			long[] mask = clip(encoding.getAttentionMask());
			long[] types = new long[ids.length];
			Map<String, OnnxTensor> inputs = new HashMap<>();
			try {
				inputs.put("input_ids", tensor(ids));
				inputs.put("attention_mask", tensor(mask));
				if (session.getInputNames().contains("token_type_ids")) {
					inputs.put("token_type_ids", tensor(types));
				}
				try (Result result = session.run(inputs)) {
					return Vectors.l2(pool(result.get(0).getValue(), mask));
				}
			}
			finally {
				for (OnnxTensor tensor : inputs.values()) {
					tensor.close();
				}
			}
		}
		catch (Exception ex) {
			throw new IllegalStateException("ONNX embed failed", ex);
		}
	}

	private OnnxTensor tensor(long[] values) throws Exception {
		return OnnxTensor.createTensor(environment, new long[][] { values });
	}

	private static long[] clip(long[] values) {
		if (values == null || values.length == 0) {
			return new long[] { 0L };
		}
		if (values.length <= MAX_TOKENS) {
			return values;
		}
		long[] clipped = new long[MAX_TOKENS];
		System.arraycopy(values, 0, clipped, 0, MAX_TOKENS);
		return clipped;
	}

	private static float[] pool(Object value, long[] mask) {
		if (value instanceof float[][][] hidden) {
			return meanPool(hidden[0], mask);
		}
		if (value instanceof float[][] sentence) {
			return sentence[0].clone();
		}
		throw new IllegalStateException("Unexpected ONNX output " + value.getClass().getName());
	}

	private static float[] meanPool(float[][] tokens, long[] mask) {
		int width = tokens[0].length;
		float[] sum = new float[width];
		int count = 0;
		int limit = Math.min(tokens.length, mask.length);
		for (int i = 0; i < limit; i++) {
			if (mask[i] == 0L) {
				continue;
			}
			count++;
			for (int dim = 0; dim < width; dim++) {
				sum[dim] += tokens[i][dim];
			}
		}
		if (count == 0) {
			count = 1;
		}
		for (int dim = 0; dim < width; dim++) {
			sum[dim] /= count;
		}
		return sum;
	}

	@Override
	public void close() throws Exception {
		session.close();
		tokenizer.close();
	}

}
