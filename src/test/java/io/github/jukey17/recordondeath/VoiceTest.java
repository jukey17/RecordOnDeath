package io.github.jukey17.recordondeath;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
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
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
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

	/** Answers the number of players with this status, and returns what was asked for. */
	private BlockingQueue<String> players(int status) {
		BlockingQueue<String> requests = new LinkedBlockingQueue<>();
		bot.createContext("/players", exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(status, -1);
				requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
			}
		});
		return requests;
	}

	/** Until the bot is told, because the answer to the request before may still be on its way. */
	private static String tell(Voice voice, int players, BlockingQueue<String> requests) throws InterruptedException {
		for (int i = 0; i < 1000; i++) {
			voice.online(players);
			String request = requests.poll(10, TimeUnit.MILLISECONDS);
			if (request != null) {
				return request;
			}
		}
		return null;
	}

	@Test
	void tellsHowManyPlay() throws Exception {
		BlockingQueue<String> requests = players(204);
		try (Voice voice = new Voice(url(), Duration.ofSeconds(10), warnings::add)) {
			voice.online(0);
			assertNull(requests.poll(200, TimeUnit.MILLISECONDS));
			assertEquals("PUT /players?online=2", tell(voice, 2, requests));
			assertEquals("PUT /players?online=1", tell(voice, 1, requests));
			for (int i = 0; i < 20; i++) {
				voice.online(1);
				assertNull(requests.poll(10, TimeUnit.MILLISECONDS));
			}
		}
		assertEquals("PUT /players?online=0", requests.poll(10, TimeUnit.SECONDS));
		assertEquals(List.of(), warnings);
	}

	@Test
	void warnsOnceThatTheBotDoesNotKnow() throws Exception {
		BlockingQueue<String> requests = players(404);
		try (Voice voice = new Voice(url(), Duration.ofSeconds(10), warnings::add)) {
			tell(voice, 1, requests);
			tell(voice, 2, requests);
			tell(voice, 3, requests);
		}
		assertEquals(1, warnings.size(), warnings.toString());
		assertTrue(warnings.getFirst().contains("the bot answered 404"), warnings.getFirst());
	}

	@Test
	void tellsAgainAfterHalfAnAnswer() throws Exception {
		BlockingQueue<String> requests = new LinkedBlockingQueue<>();
		bot.createContext("/players", exchange -> {
			requests.add(exchange.getRequestURI().toString());
			exchange.sendResponseHeaders(500, 100);
			exchange.getResponseBody().write(OGG);
			exchange.getResponseBody().flush();
		});
		try (Voice voice = new Voice(url(), Duration.ofMillis(300), warnings::add)) {
			assertEquals("/players?online=1", tell(voice, 1, requests));
			assertEquals("/players?online=2", tell(voice, 2, requests));
		}
		assertEquals(1, warnings.size(), warnings.toString());
		assertTrue(warnings.getFirst().contains("within 300 ms"), warnings.getFirst());
	}

	@Test
	void finishesTellingThatNobodyPlaysBeforeTheStop() throws Exception {
		BlockingQueue<String> begun = new LinkedBlockingQueue<>();
		BlockingQueue<String> answered = new LinkedBlockingQueue<>();
		bot.createContext("/players", exchange -> {
			try (exchange) {
				String request = exchange.getRequestURI().toString();
				begun.add(request);
				if (request.endsWith("=0")) {
					Thread.sleep(300);
				}
				exchange.sendResponseHeaders(204, -1);
				answered.add(request);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		long closing;
		try (Voice voice = new Voice(url(), Duration.ofSeconds(10), warnings::add)) {
			tell(voice, 1, begun);
			assertEquals("/players?online=0", tell(voice, 0, begun));
			closing = System.nanoTime();
		}
		assertTrue(System.nanoTime() - closing > 100_000_000, "did not wait");
		assertEquals("/players?online=1", answered.poll(10, TimeUnit.SECONDS));
		assertEquals("/players?online=0", answered.poll(10, TimeUnit.SECONDS));
		assertEquals(List.of(), warnings);
	}

	@Test
	void doesNotHoldUpTheStopWithoutTheBot() {
		bot.createContext("/players", exchange -> {
			try {
				over.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		assertTimeoutPreemptively(Duration.ofSeconds(8), () -> {
			try (Voice voice = new Voice(url(), Duration.ofSeconds(60), warnings::add)) {
				voice.online(1);
			}
		});
		assertEquals(List.of(), warnings);
	}

	@Test
	void refusesOtherAddresses() {
		for (String url : List.of("127.0.0.1:8765", "localhost:8765/voice", "/voice", "ftp://localhost/voice", "http:///voice", "http://a b/", "http://localhost/?x=1", "http://me@localhost/", "http://localhost:70000/", "http://localhost/#x")) {
			assertThrows(IllegalArgumentException.class, () -> new Voice(url, Duration.ofSeconds(1), warnings::add), url);
		}
	}
}
