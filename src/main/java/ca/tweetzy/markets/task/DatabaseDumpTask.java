package ca.tweetzy.markets.task;

import ca.tweetzy.flight.utils.Common;
import ca.tweetzy.markets.Markets;
import ca.tweetzy.markets.settings.Settings;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Task that performs daily MySQL database dumps using mysqldump.
 * The dump is saved to plugins/Markets/db-snapshot/latest-dump.sql
 */
public final class DatabaseDumpTask {

	private static final String DUMP_FOLDER = "db-snapshot";
	private static final String DUMP_FILENAME = "latest-dump.sql";
	private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

	private BukkitTask scheduledTask;

	/**
	 * Starts the daily database dump scheduler.
	 * This should be called during plugin startup.
	 */
	public void start() {
		if (!Settings.DATABASE_DUMP_ENABLED.getBoolean()) {
			Common.log("&7Database dump is disabled in config.");
			return;
		}

		if (!Settings.DATABASE_USE.getBoolean()) {
			Common.log("&cDatabase dump requires MySQL to be enabled. SQLite dumps are not supported.");
			return;
		}

		scheduleDailyDump();
	}

	/**
	 * Stops the scheduled task.
	 * This should be called during plugin shutdown.
	 */
	public void stop() {
		if (scheduledTask != null && !scheduledTask.isCancelled()) {
			scheduledTask.cancel();
			scheduledTask = null;
		}
	}

	/**
	 * Schedules the daily dump task to run at the configured time.
	 */
	private void scheduleDailyDump() {
		String timeConfig = Settings.DATABASE_DUMP_TIME.getString();
		LocalTime targetTime;

		try {
			targetTime = LocalTime.parse(timeConfig, TIME_FORMAT);
		} catch (DateTimeParseException e) {
			Common.log("&cInvalid database dump time format: " + timeConfig + ". Using default 03:00");
			targetTime = LocalTime.of(3, 0);
		}

		long delayTicks = calculateDelayTicks(targetTime);
		long periodTicks = 20L * 60 * 60 * 24; // 24 hours in ticks

		Common.log("&7Database dump scheduled for " + targetTime.format(TIME_FORMAT) + " daily.");
		Common.log("&7Next dump in approximately " + (delayTicks / 20 / 60) + " minutes.");

		scheduledTask = Bukkit.getScheduler().runTaskTimerAsynchronously(
				Markets.getInstance(),
				this::performDump,
				delayTicks,
				periodTicks
		);
	}

	/**
	 * Calculates the delay in ticks until the next occurrence of the target time.
	 */
	private long calculateDelayTicks(LocalTime targetTime) {
		LocalDateTime now = LocalDateTime.now();
		LocalDateTime nextRun = now.toLocalDate().atTime(targetTime);

		// If the target time has already passed today, schedule for tomorrow
		if (now.toLocalTime().isAfter(targetTime)) {
			nextRun = nextRun.plusDays(1);
		}

		long delaySeconds = ChronoUnit.SECONDS.between(now, nextRun);
		return delaySeconds * 20L; // Convert to ticks (20 ticks per second)
	}

	/**
	 * Performs the actual database dump using mysqldump.
	 */
	private void performDump() {
		Common.log("&7Starting database dump...");

		File dumpFolder = new File(Markets.getInstance().getDataFolder(), DUMP_FOLDER);
		if (!dumpFolder.exists() && !dumpFolder.mkdirs()) {
			Common.log("&cFailed to create dump directory: " + dumpFolder.getAbsolutePath());
			return;
		}

		File dumpFile = new File(dumpFolder, DUMP_FILENAME);

		String mysqldumpPath = Settings.DATABASE_DUMP_MYSQLDUMP_PATH.getString();
		String host = Settings.DATABASE_HOST.getString();
		int port = Settings.DATABASE_PORT.getInt();
		String database = Settings.DATABASE_NAME.getString();
		String username = Settings.DATABASE_USERNAME.getString();
		String password = Settings.DATABASE_PASSWORD.getString();
		String tablePrefix = Settings.DATABASE_TABLE_PREFIX.getString();

		try {
			ProcessBuilder processBuilder = new ProcessBuilder(
					mysqldumpPath,
					"--host=" + host,
					"--port=" + port,
					"--user=" + username,
					"--password=" + password,
					"--result-file=" + dumpFile.getAbsolutePath(),
					"--single-transaction",
					"--quick",
					"--lock-tables=false",
					database,
					// Export only tables with our prefix
					"--tables",
					tablePrefix + "markets",
					tablePrefix + "user",
					tablePrefix + "category",
					tablePrefix + "category_item",
					tablePrefix + "user_preferences",
					tablePrefix + "market_item_offers",
					tablePrefix + "market_settings",
					tablePrefix + "market_layout",
					tablePrefix + "offline_payment",
					tablePrefix + "market_offer",
					tablePrefix + "market_request",
					tablePrefix + "bank_entry",
					tablePrefix + "review",
					tablePrefix + "request",
					tablePrefix + "transaction",
					tablePrefix + "infinite_items"
			);

			// Don't inherit environment to avoid exposing credentials
			processBuilder.redirectErrorStream(true);

			Process process = processBuilder.start();

			// Read any output (including errors)
			StringBuilder output = new StringBuilder();
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
				String line;
				while ((line = reader.readLine()) != null) {
					output.append(line).append("\n");
				}
			}

			boolean completed = process.waitFor(5, TimeUnit.MINUTES);

			if (!completed) {
				process.destroyForcibly();
				Common.log("&cDatabase dump timed out after 5 minutes.");
				return;
			}

			int exitCode = process.exitValue();
			if (exitCode == 0) {
				Common.log("&aDatabase dump completed successfully: " + dumpFile.getAbsolutePath());
				Common.log("&7Dump file size: " + formatFileSize(dumpFile.length()));
			} else {
				Common.log("&cDatabase dump failed with exit code: " + exitCode);
				if (output.length() > 0) {
					Common.log("&cOutput: " + output.toString().trim());
				}
			}

		} catch (Exception e) {
			Markets.getInstance().getLogger().log(Level.SEVERE, "Failed to perform database dump", e);
			Common.log("&cDatabase dump failed: " + e.getMessage());
		}
	}

	/**
	 * Formats a file size in bytes to a human-readable string.
	 */
	private String formatFileSize(long bytes) {
		if (bytes < 1024) return bytes + " B";
		int exp = (int) (Math.log(bytes) / Math.log(1024));
		String pre = "KMGTPE".charAt(exp - 1) + "";
		return String.format("%.1f %sB", bytes / Math.pow(1024, exp), pre);
	}

	/**
	 * Manually triggers a database dump. Useful for admin commands.
	 */
	public void triggerManualDump() {
		if (!Settings.DATABASE_USE.getBoolean()) {
			Common.log("&cDatabase dump requires MySQL to be enabled.");
			return;
		}

		Bukkit.getScheduler().runTaskAsynchronously(Markets.getInstance(), this::performDump);
	}
}
