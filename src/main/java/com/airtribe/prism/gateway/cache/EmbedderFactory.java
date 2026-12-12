package com.airtribe.prism.gateway.cache;

import java.nio.file.Files;
import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EmbedderFactory {

	private static final Logger log = LoggerFactory.getLogger(EmbedderFactory.class);

	private EmbedderFactory() {
	}

	public static Embedder select(Path directory) {
		Path dir = directory == null ? Path.of("models", "minilm") : directory;
		Path model = dir.resolve("model.onnx");
		Path tokenizer = dir.resolve("tokenizer.json");
		if (Files.isRegularFile(model) && Files.isRegularFile(tokenizer)) {
			try {
				Embedder embedder = new OnnxMiniLmEmbedder(model, tokenizer);
				log.info("Semantic embedder active: {}", embedder.name());
				return embedder;
			}
			catch (Exception ex) {
				log.warn("ONNX embedder unavailable ({}), falling back to hashing", ex.getClass().getSimpleName());
			}
		}
		else {
			log.info("Semantic embedder active: hashing (no ONNX model in {})", dir.toAbsolutePath());
		}
		return new HashingEmbedder();
	}

}
