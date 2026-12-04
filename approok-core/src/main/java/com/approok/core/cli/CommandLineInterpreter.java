package com.approok.core.cli;

import java.io.BufferedReader;

import com.approok.core.Context;
import com.approok.core.async.Handler;

/**
 * Interactive module sharing a reader with the console. Install an exit callback
 * before dispatching input so that the module can return control to its owner.
 */
public interface CommandLineInterpreter {

	/** {@return the module name used in prompts} */
	public String name();

	/** {@return the runtime the module inspects} */
	public Context getContext();

	/**
	 * Interprets a command line and can prompt for further input.
	 * @param command entered command text
	 */
	void interpretCommandInput(String command);

	/** Prompts for another command and dispatches it when read. */
	void inputRecycle();

	/** {@return the input reader shared with the enclosing console} */
	BufferedReader reader();

	/**
	 * Installs the callback used when leaving the module.
	 * @param onExit callback that receives a null argument
	 */
	void onExit(Handler<Void> onExit);

	/** {@return the currently installed exit callback, or null if unset} */
	Handler<Void> onExit();


}
