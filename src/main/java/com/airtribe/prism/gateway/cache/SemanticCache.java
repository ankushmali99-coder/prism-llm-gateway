package com.airtribe.prism.gateway.cache;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.airtribe.prism.gateway.config.PrismSettings;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Per-key semantic cache. The scope is the virtual key, the model, and a hash of every
 * message before the last user turn. Only that last user text is embedded.
 *
 * <p>For {@code auto}, the caller passes the resolved tier alias ({@code fast} or {@code smart}),
 * not the word {@code auto} and not the concrete provider model. {@code auto} covers two
 * answer qualities, so one scope would mix a lookup with a proof. The tier alias is the same
 * scope an explicit {@code fast} or {@code smart} request uses, so a repeat hits either way.
 * The concrete model is only which provider was up. A request that names {@code alpha-small}
 * directly keeps its own scope.
 */
@Service
public class SemanticCache {

	private static final Logger log = LoggerFactory.getLogger(SemanticCache.class);

	private final JdbcTemplate jdbc;

	private final Embedder embedder;

	private final Clock clock;

	private final PrismSettings settings;

	private final JsonMapper mapper = JsonMapper.builder().build();

	public SemanticCache(JdbcTemplate jdbc, Embedder embedder, Clock clock, PrismSettings settings) {
		this.jdbc = jdbc;
		this.embedder = embedder;
		this.clock = clock;
		this.settings = settings;
	}

	public CacheScope buildScope(String keyId, String model, JsonNode messages) {
		if (keyId == null || model == null || messages == null || !messages.isArray()) {
			return null;
		}
		int lastUser = -1;
		for (int i = 0; i < messages.size(); i++) {
			if ("user".equalsIgnoreCase(messages.get(i).path("role").asString(""))) {
				lastUser = i;
			}
		}
		if (lastUser < 0) {
			return null;
		}
		String text = messages.get(lastUser).path("content").asString("");
		if (text.isBlank()) {
			return null;
		}
		StringBuilder prefix = new StringBuilder();
		for (int i = 0; i < lastUser; i++) {
			JsonNode message = messages.get(i);
			prefix.append(message.path("role").asString("")).append('\n');
			prefix.append(message.path("content").asString("")).append('\n');
		}
		return new CacheScope(keyId, model, sha256(prefix.toString()), text);
	}

	/**
	 * Loads at most {@code cache-max-candidates} rows already filtered by key, model, prefix,
	 * and expiry. Another tenant's rows are never read. A vector with a different dimension
	 * (hashing versus ONNX) is a miss. {@code hit_count} is incremented with one UPDATE.
	 */
	public Optional<CacheHit> lookup(CacheScope scope, double threshold) {
		try {
			float[] query = embedder.embed(scope.text());
			List<Row> rows = jdbc.query("""
					SELECT id, embedding, response::text AS response_text, prompt_tokens, completion_tokens
					FROM cache_entries
					WHERE virtual_key = ? AND model = ? AND prefix_hash = ?
					  AND (expires_at IS NULL OR expires_at > ?)
					ORDER BY created_at DESC
					LIMIT ?
					""", (rs, row) -> new Row(rs.getLong("id"), EmbeddingCodec.decode(rs.getBytes("embedding")),
					rs.getString("response_text"), rs.getLong("prompt_tokens"), rs.getLong("completion_tokens")),
					scope.keyId(), scope.model(), scope.prefixHash(), Timestamp.from(clock.instant()),
					settings.getCacheMaxCandidates());
			Row best = null;
			double bestScore = Double.NEGATIVE_INFINITY;
			for (Row row : rows) {
				double score = Vectors.dot(query, row.embedding());
				if (Double.isNaN(score)) {
					continue;
				}
				if (score > bestScore) {
					bestScore = score;
					best = row;
				}
			}
			if (best == null || bestScore < threshold) {
				return Optional.empty();
			}
			jdbc.update("UPDATE cache_entries SET hit_count = hit_count + 1 WHERE id = ?", best.id());
			JsonNode body = mapper.readTree(best.response());
			return Optional.of(new CacheHit(body, best.promptTokens(), best.completionTokens(), bestScore));
		}
		catch (RuntimeException ex) {
			log.warn("Cache lookup failed ({})", ex.getClass().getSimpleName());
			return Optional.empty();
		}
	}

	/** Stores a finished non-streaming success. Errors and partial streams are never written here. */
	public void store(CacheScope scope, JsonNode response, long promptTokens, long completionTokens) {
		try {
			float[] vector = embedder.embed(scope.text());
			Timestamp expires = Timestamp.from(clock.instant().plus(settings.getCacheTtl()));
			jdbc.update(connection -> {
				var statement = connection.prepareStatement("""
						INSERT INTO cache_entries (
						    virtual_key, model, prefix_hash, embedding, response,
						    prompt_tokens, completion_tokens, expires_at
						) VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)
						""");
				statement.setString(1, scope.keyId());
				statement.setString(2, scope.model());
				statement.setString(3, scope.prefixHash());
				statement.setBytes(4, EmbeddingCodec.encode(vector));
				statement.setString(5, mapper.writeValueAsString(response));
				statement.setLong(6, promptTokens);
				statement.setLong(7, completionTokens);
				statement.setTimestamp(8, expires);
				return statement;
			});
		}
		catch (RuntimeException ex) {
			log.warn("Could not store a cache entry ({})", ex.getClass().getSimpleName());
		}
	}

	private static String sha256(String text) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (Exception ex) {
			throw new IllegalStateException("SHA-256 is unavailable", ex);
		}
	}

	private record Row(long id, float[] embedding, String response, long promptTokens, long completionTokens) {
	}

}
