package io.github.jukey17.recordondeath;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class VoiceTest {
	private static final byte[] OGG = "OggS and so on".getBytes(StandardCharsets.UTF_8);

	private interface Answer {
		void to(HttpExchange exchange) throws IOException, InterruptedException;
	}

	private final List<String> warnings = new CopyOnWriteArrayList<>();
	private final CountDownLatch over = new CountDownLatch(1);
	private final ExecutorService threads = Executors.newCachedThreadPool();
	private HttpServer bot;
	private String asked;

	@BeforeEach
	void start() throws IOException {
		bot = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		bot.setExecutor(threads);
		bot.start();
	}

	@AfterEach
	void stop() {
		over.countDown();
		bot.stop(0);
		threads.shutdownNow();
	}

	private String url() {
		return "http://127.0.0.1:" + bot.getAddress().getPort() + "/voice";
	}

	private Map<String, byte[]> files(int timeoutMillis, Answer answer) throws Exception {
		bot.createContext("/voice", exchange -> {
			asked = exchange.getRequestURI().toString();
			try (exchange) {
				answer.to(exchange);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		return files(timeoutMillis);
	}

	private Map<String, byte[]> files(int timeoutMillis) throws Exception {
		try (Voice voice = new Voice(url(), Duration.ofMillis(timeoutMillis), warnings::add)) {
			return voice.files(Instant.ofEpochMilli(1000), Instant.ofEpochMilli(71_234)).get(20, TimeUnit.SECONDS);
		}
	}

	private static Answer answer(int status, byte[] body) {
		return exchange -> {
			exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
			exchange.getResponseBody().write(body);
		};
	}

	private void assertWarning(Map<String, byte[]> files, String reason) {
		assertEquals(Map.of(), files);
		assertEquals(1, warnings.size(), warnings.toString());
		assertTrue(warnings.getFirst().contains(reason), warnings.getFirst());
	}

	@Test
	void hasTheVoiceAndTheTimes() throws Exception {
		Map<String, byte[]> files = files(10_000, answer(200, OGG));
		assertEquals("/voice?from=1000&to=71234", asked);
		assertEquals(2, files.size());
		assertArrayEquals(OGG, files.get("voice.ogg"));
		assertEquals("{\"recording\":{\"start\":1000,\"end\":71234},\"voice\":{\"start\":1000,\"end\":71234}}",
				new String(files.get("voice.json"), StandardCharsets.UTF_8));
		assertEquals(List.of(), warnings);
	}

	@Test
	void isSilentWhenNobodySpoke() throws Exception {
		assertEquals(Map.of(), files(10_000, exchange -> exchange.sendResponseHeaders(204, -1)));
		assertEquals(List.of(), warnings);
	}

	@Test
	void saysWhatTheBotSays() throws Exception {
		assertWarning(files(10_000, answer(503, "the bot was\u001b[31m not in the call\nmore\n".getBytes(StandardCharsets.UTF_8))),
				"503 the bot was?[31m not in the call");
		assertEquals(1, warnings.getFirst().lines().count());
	}

	@Test
	void keepsTheLogShort() throws Exception {
		assertWarning(files(10_000, answer(500, "x".repeat(5000).getBytes(StandardCharsets.UTF_8))), "500 xxx");
		assertTrue(warnings.getFirst().length() < 300);
	}

	@Test
	void doesNotAskForNothing() throws Exception {
		try (Voice voice = new Voice(url(), Duration.ofSeconds(10), warnings::add)) {
			assertEquals(Map.of(), voice.files(Instant.ofEpochMilli(5), Instant.ofEpochMilli(5)).get(20, TimeUnit.SECONDS));
		}
		assertEquals(List.of(), warnings);
	}

	@Test
	void refusesWhatIsNotOgg() throws Exception {
		assertWarning(files(10_000, answer(200, "Og".getBytes(StandardCharsets.UTF_8))), "Ogg");
	}

	@Test
	void refusesTooMuch() throws Exception {
		assertWarning(files(10_000, answer(200, new byte[10_000_001])), "");
	}

	@Test
	void refusesHalfAnAnswer() throws Exception {
		assertWarning(files(10_000, exchange -> {
			exchange.sendResponseHeaders(200, 100);
			exchange.getResponseBody().write(OGG);
		}), "");
	}

	@Test
	void doesNotWaitForAnAnswerForever() throws Exception {
		assertWarning(files(300, exchange -> over.await()), "within 300 ms");
	}

	@Test
	void doesNotWaitForTheEndOfAnAnswerForever() throws Exception {
		assertWarning(files(300, exchange -> {
			exchange.sendResponseHeaders(200, 0);
			OutputStream body = exchange.getResponseBody();
			body.write(OGG);
			body.flush();
			over.await();
		}), "within 300 ms");
	}

	@Test
	void managesWithoutTheBot() throws Exception {
		bot.stop(0);
		assertWarning(files(10_000), "cannot connect");
	}

	@Test
	void refusesOtherAddresses() {
		for (String url : List.of("127.0.0.1:8765", "localhost:8765/voice", "/voice", "ftp://localhost/voice", "http:///voice", "http://a b/", "http://localhost/?x=1", "http://me@localhost/", "http://localhost:70000/", "http://localhost/#x")) {
			assertThrows(IllegalArgumentException.class, () -> new Voice(url, Duration.ofSeconds(1), warnings::add), url);
		}
	}
}
