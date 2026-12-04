package com.approok.core.cli;

import java.io.BufferedReader;

import com.approok.core.Context;
import com.approok.core.async.Handler;

/**
 * Base for command modules sharing an input reader and runtime context. A subclass
 * handles its own commands before calling the base implementation to prompt again
 * or dispatch the exit callback.
 */
public abstract class AbstractCommandLineInterpreter implements CommandLineInterpreter {

	private final Context context;
	private final BufferedReader reader;
	private Handler<Void> onExit;


	/**
	 * Retains the context and input reader.
	 * @param context runtime to inspect
	 * @param reader shared console input
	 */
	public AbstractCommandLineInterpreter(Context context, BufferedReader reader) {
		this.context = context;
		this.reader = reader;
	}
	
	
	@Override
	public Context getContext() {
		return context;
	}

	/**
	 * Invokes the installed callback for {@code exit}, ignoring case, and otherwise reads
	 * another command from the prompt.
	 * @param command non-null command text
	 * @throws NullPointerException if the command is null or the exit callback is missing on exit
	 */
	@Override
	public void interpretCommandInput(String command) {
		
		if (command.equalsIgnoreCase("exit")) {
			onExit().handle(null);
		}else {
			
			inputRecycle();
		}

	}

	@Override
	public void inputRecycle() {
		try {
			System.out.print("Enter Command (" + name() + "):");
			interpretCommandInput(reader.readLine());
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	@Override
	public BufferedReader reader() {
		return reader;
	}

	@Override
	public Handler<Void> onExit() {
		return onExit;
	}

	@Override
	public void onExit(Handler<Void> onExit) {
		this.onExit = onExit;
	}

}
