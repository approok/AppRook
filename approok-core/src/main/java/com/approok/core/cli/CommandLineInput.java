package com.approok.core.cli;

import java.io.BufferedReader;
import java.io.InputStreamReader;

import com.approok.core.Context;
import com.approok.core.utils.ANSI;

/**
 * Selects a cluster or cache interpreter from the console using the supplied runtime
 * context. Reads are synchronous and can recurse as the interpreter returns to its prompt.
 */
public class CommandLineInput {

	/** Reader. */
	protected BufferedReader mReader;
	private Context context;

	/**
	 * Prints the menu banner and wraps standard input for console reads.
	 * @param context running application context
	 */
	public CommandLineInput(Context context) {
		this.setContext(context);
		System.out.println();
		System.out.println(ANSI.ANSI_WHITE + ANSI.ANSI_BG_BLUE + "--------- AppRook CLI ---------" + ANSI.ANSI_RESET);
		mReader = new BufferedReader(new InputStreamReader(System.in));
	}

	/**
	 * Reads a module selection from standard input and dispatches it to the interpreter.
	 * The call can block waiting for console input.
	 */
	public void readLine() {
		try {

			System.out.print(ANSI.ANSI_WHITE + ANSI.ANSI_BG_BLUE + "Select Module (enter ls to list) :"+ ANSI.ANSI_RESET);
			String command = mReader.readLine();
			if (command==null) {
				readLine();
				return;
			}
			command=command.trim();
			CommandLineInterpreter commandLineInterpreter = null;
			
			if (command.equalsIgnoreCase("ls")) {
				System.out.println(ANSI.ANSI_WHITE + ANSI.ANSI_BG_PURPLE + "1 - Cluster" + ANSI.ANSI_RESET);
				System.out.println(ANSI.ANSI_WHITE + ANSI.ANSI_BG_PURPLE + "2 - Cache" + ANSI.ANSI_RESET);
				readLine();
				return;
			}
			
			if (command.equalsIgnoreCase("cluster")) {
				commandLineInterpreter = new ClusterCommandLineInterpreter(getContext(),mReader );
			}
			if (command.equalsIgnoreCase("cache")) {
				commandLineInterpreter = new CacheCommandLineInterpreter(getContext(),mReader);
				
			}
			if (commandLineInterpreter!=null) {
				commandLineInterpreter.onExit(ex->{
					readLine();
				});
				commandLineInterpreter.interpretCommandInput(command);
			}else {
				System.out.println(ANSI.ANSI_WHITE + ANSI.ANSI_BG_RED+ "Invalid Module" + ANSI.ANSI_RESET);
				readLine();
			}
	

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the context.
	 *
	 * @param context new context
	 */
	public void setContext(Context context) {
		this.context = context;
	}
}
