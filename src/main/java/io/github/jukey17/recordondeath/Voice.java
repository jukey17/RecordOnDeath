package io.github.jukey17.recordondeath;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Gets what was said during a replay from the bot in voice/. A replay is never lost because of it, it only has no voice.
 * Also tells the bot how many players there are, because it is in the call only while someone plays.
 */
final class Voice implements AutoCloseable {
	/** As long as the longest replay is about 5 MB. */
	private static final int MAX_BYTES = 10_000_000;
	private static final int MAX_MESSAGE = 200;
	/** The bot takes the server for stopped after 30 seconds. */
	private static final Duration REPEAT = Duration.ofSeconds(10);
	/** Delays the stop of the server. */
	private static final Duration GOODBYE = Duration.ofSeconds(1);
	private static final byte[] OGG = "OggS".getBytes(StandardCharsets.US_ASCII);

	private final HttpClient client;
	private final String url;
	private final Duration timeout;
	private final Consumer<String> warn;

	private int told;
	private long toldAt;
	private CompletableFuture<Void> telling = CompletableFuture.completedFuture(null);
	/** So that there is one warning, not one every 10 seconds. */
	private volatile boolean unheard;

	/**
	 * @param url where the bot hands out the voices, without a query
	 * @param timeout for everything, also for an answer that has begun
	 * @param warn is told why a replay has no voice, on any thread
	 * @throws IllegalArgumentException when the URL cannot be used
	 */
	Voice(String url, Duration timeout, Consumer<String> warn) {
		if (!isAddress(url)) {
			throw new IllegalArgumentException("not an address like http://127.0.0.1:8765/voice");
		}
		client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
		this.url = url;
		this.timeout = timeout;
		this.warn = warn;
	}

	private static boolean isAddress(String url) {
		URI uri;
		try {
			uri = new URI(url);
		} catch (URISyntaxException e) {
			return false;
		}
		return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) && uri.getHost() != null
				&& uri.getPort() != 0 && uri.getPort() <= 65535 && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null;
	}

	/** The files for a replay that shows this time: none when nobody spoke or something is wrong. It never fails. */
	CompletableFuture<Map<String, byte[]>> files(Instant start, Instant end) {
		long from = start.toEpochMilli();
		long to = end.toEpochMilli();
		if (from >= to) {
			return CompletableFuture.completedFuture(Map.of());
		}
		HttpRequest request = HttpRequest.newBuilder(URI.create(url + "?from=" + from + "&to=" + to)).build();
		CompletableFuture<HttpResponse<byte[]>> exchange = client.sendAsync(request,
				HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_BYTES));
		// The timeout of the request itself would end with the headers.
		return exchange.copy().orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).thenApply(response -> {
			if (response.statusCode() == 204) {
				return Map.<String, byte[]>of();
			}
			byte[] body = response.body();
			if (response.statusCode() != 200) {
				throw new CompletionException(new IOException("the bot answered " + response.statusCode() + " " + new String(body, StandardCharsets.UTF_8)));
			}
			if (!Arrays.equals(body, 0, Math.min(OGG.length, body.length), OGG, 0, OGG.length)) {
				throw new CompletionException(new IOException("the bot did not answer with Ogg"));
			}
			return Map.of("voice.ogg", body, "voice.json", times(from, to).getBytes(StandardCharsets.UTF_8));
		}).exceptionally(failure -> {
			exchange.cancel(true);
			warn.accept("a replay is saved without the voice chat: " + reason(failure));
			return Map.of();
		});
	}

	/** Tells the bot how many players are on the server, if that is news to it. To be called regularly, on one thread. */
	void online(int players) {
		boolean known = players == told && (players == 0 || System.nanoTime() - toldAt < REPEAT.toNanos());
		// One after the other, so that they arrive in this order.
		if (!known && telling.isDone()) {
			tell(players);
		}
	}

	private void tell(int players) {
		told = players;
		toldAt = System.nanoTime();
		HttpRequest request = HttpRequest.newBuilder(URI.create(url).resolve("players?online=" + players))
				.PUT(HttpRequest.BodyPublishers.noBody()).build();
		CompletableFuture<HttpResponse<Void>> exchange = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
		telling = exchange.copy().orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).thenAccept(response -> {
			if (response.statusCode() != 204) {
				throw new CompletionException(new IOException("the bot answered " + response.statusCode()));
			}
			unheard = false;
		}).exceptionally(failure -> {
			exchange.cancel(true);
			if (!unheard) {
				unheard = true;
				warn.accept("the bot that records the voice chat does not know who plays, so it is not in the call: " + reason(failure));
			}
			return null;
		});
	}

	/** In milliseconds since 1970. The two are the same, unless a later version asks for more than the replay shows. */
	private static String times(long from, long to) {
		String span = "{\"start\":" + from + ",\"end\":" + to + "}";
		return "{\"recording\":" + span + ",\"voice\":" + span + "}";
	}

	private String reason(Throwable failure) {
		Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
		if (cause instanceof TimeoutException) {
			return "no complete answer within " + timeout.toMillis() + " ms";
		}
		if (cause instanceof ConnectException) {
			return "cannot connect to the bot";
		}
		// Part of it may come from the other side.
		String line = String.valueOf(cause.getMessage() == null ? cause : cause.getMessage()).strip().lines().findFirst().orElse("");
		return line.substring(0, Math.min(MAX_MESSAGE, line.length())).replaceAll("\\p{Cntrl}", "?");
	}

	private void finishTelling() {
		telling.copy().completeOnTimeout(null, GOODBYE.toMillis(), TimeUnit.MILLISECONDS).join();
	}

	/** Nobody plays any more. If the bot does not get to know it, it notices after a while. */
	@Override
	public void close() {
		unheard = true; // no warning, the server stops
		finishTelling();
		if (told > 0) {
			tell(0);
			finishTelling();
		}
		client.shutdownNow();
	}
}
