package com.approok.management;

import java.io.Console;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.util.Arrays;

/** Creates the local management administrator from a terminal. */
public final class ManagementAdminSetup {
	private ManagementAdminSetup() {
	}

	/**
	 * Prompts for the password twice and creates a new administrator file.
	 * @param args administrator username and optional file path
	 */
	public static void main(String[] args) {
		if (args.length == 0 || args.length > 2 || "--help".equals(args[0])) {
			System.out.println("Usage: ManagementAdminSetup <username> [user-file]");
			System.out.println("Default user file: " + ManagementConfig.DEFAULT_USER_FILE);
			if (args.length == 0 || args.length > 2) System.exit(2);
			return;
		}
		try {
			String userName = ManagementUserRepository.validateUserName(args[0]);
			Path file = Path.of(args.length == 2 ? args[1] : ManagementConfig.DEFAULT_USER_FILE);
			Console console = System.console();
			if (!isInteractiveTerminal(console)) {
				throw new IllegalStateException("Run the setup command in an interactive terminal");
			}
			char[] password = console.readPassword("Management password: ");
			char[] confirmation = null;
			try {
				confirmation = console.readPassword("Confirm management password: ");
				if (password == null || !Arrays.equals(password, confirmation)) {
					throw new IllegalArgumentException("The passwords do not match");
				}
				ManagementUserRepository.createUserFile(file, userName, password);
			} finally {
				if (password != null) Arrays.fill(password, '\0');
				if (confirmation != null) Arrays.fill(confirmation, '\0');
			}
			console.printf("Created management administrator file %s%n", file.toAbsolutePath().normalize());
		} catch (FileAlreadyExistsException e) {
			System.err.println("The management administrator file already exists: " + e.getFile());
			System.exit(1);
		} catch (IOException | RuntimeException e) {
			System.err.println("Management setup failed: " + e.getMessage());
			System.exit(1);
		}
	}

	private static boolean isInteractiveTerminal(Console console) {
		if (console == null) return false;
		try {
			return Boolean.TRUE.equals(Console.class.getMethod("isTerminal").invoke(console));
		} catch (NoSuchMethodException java21) {
			// The Java 21 default console exists only when standard input and output are terminals.
			return "java.base".equals(System.getProperty("jdk.console", "java.base"));
		} catch (ReflectiveOperationException unavailable) {
			return false;
		}
	}
}
