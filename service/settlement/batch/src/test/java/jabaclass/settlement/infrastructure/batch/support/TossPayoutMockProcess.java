package jabaclass.settlement.infrastructure.batch.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** 별도 JVM/파일 DB로 실행하는 실제 테스트 서버. 테스트 종료 시 프로세스와 파일을 정리한다. */
public final class TossPayoutMockProcess implements AutoCloseable {
	private final Path directory;
	private final int port;
	private final List<String> extraArgs;
	private Process process;

	public TossPayoutMockProcess(String... extraArgs) {
		this.extraArgs = List.of(extraArgs);
		try {
			directory = Files.createTempDirectory("settlement-toss-payout-mock-");
			try (ServerSocket socket = new ServerSocket(0)) {
				port = socket.getLocalPort();
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	public synchronized String url() {
		if (process == null || !process.isAlive()) {
			start();
		}
		return "http://localhost:" + port;
	}

	private void start() {
		try {
			String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
			List<String> command = new ArrayList<>(List.of(
				java,
				"-Xmx192m",
				"-jar",
				System.getProperty("toss.payout.mock.jar"),
				"--server.port=" + port,
				"--spring.datasource.url=jdbc:h2:file:" + directory.resolve("ledger") + ";DB_CLOSE_ON_EXIT=FALSE",
				"--spring.datasource.username=sa",
				"--spring.datasource.password=",
				"--spring.datasource.driver-class-name=org.h2.Driver",
				"--spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
				"--spring.jpa.hibernate.ddl-auto=update",
				"--spring.main.banner-mode=off",
				"--logging.level.root=WARN"
			));
			command.addAll(extraArgs);
			process = new ProcessBuilder(command)
				.directory(directory.toFile())
				.redirectErrorStream(true)
				.redirectOutput(directory.resolve("server.log").toFile())
				.start();
			HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
			long end = System.nanoTime() + Duration.ofSeconds(25).toNanos();
			while (System.nanoTime() < end && process.isAlive()) {
				try {
					HttpResponse<String> response = http.send(
						HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
							.timeout(Duration.ofSeconds(1))
							.GET()
							.build(), HttpResponse.BodyHandlers.ofString());
					if (response.statusCode() == 200) {
						return;
					}
				} catch (IOException ignored) {
				}
				Thread.sleep(50);
			}
			throw new IllegalStateException("모의 서버 시작 실패: " + Files.readString(directory.resolve("server.log")));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

	public synchronized void restart() {
		stop();
		start();
	}

	private void stop() {
		if (process == null) {
			return;
		}
		process.destroy();
		try {
			if (!process.waitFor(10, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				process.waitFor(5, TimeUnit.SECONDS);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			process.destroyForcibly();
		}
		process = null;
	}

	public synchronized void close() {
		stop();
		try (Stream<Path> paths = Files.walk(directory)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(path);
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
