package com.approok.core.cli;

import java.io.BufferedReader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.approok.cache.WiCache;
import com.approok.core.Context;
import com.approok.core.cluster.Cluster;
import com.approok.core.utils.ANSI;

/**
 * Interactive console module. The {@code ls} command lists registered caches in the current context.
 * The {@code exit} command returns control through the installed callback.
 */
public class CacheCommandLineInterpreter extends AbstractCommandLineInterpreter {



	private Map<String, List<String>> operableCommands;

	/**
	 * Creates a module using the console's reader.
	 * @param context running context to inspect
	 * @param reader input shared with the parent console
	 */
	public CacheCommandLineInterpreter(Context context, BufferedReader reader) {
		super(context, reader);
		setOperableCommands(new HashMap<String, List<String>>());
	}

	@Override
	public void interpretCommandInput(String command) {

		String[] commands = command.split(" ");

		if (commands[0].trim().equalsIgnoreCase("ls")) {
			if (getContext().caching().getCaches().values().size()==0) {
				System.out.println(ANSI.ANSI_BG_WHITE + ANSI.ANSI_BG_PURPLE + "[There is no caches initialized yet for this node!]" + ANSI.ANSI_RESET);
			}
			for (WiCache< ?> cache : getContext().caching().getCaches().values()) {
				System.out.println(ANSI.ANSI_BG_WHITE + ANSI.ANSI_BG_PURPLE + cache + ANSI.ANSI_RESET);
			}

		}
		
		super.interpretCommandInput(command);

	}

	@Override
	public String name() {
		return "Cache";
	}

	/** {@return the stored command map by reference} */
	public Map<String, List<String>> getOperableCommands() {
		return operableCommands;
	}

	/**
	 * Replaces the stored map. Command dispatch uses the built-in {@code ls} and {@code exit} paths.
	 * @param operableCommands replacement map
	 */
	public void setOperableCommands(Map<String, List<String>> operableCommands) {
		this.operableCommands = operableCommands;
	}

	/** {@return the cluster associated with the module context, possibly null} */
	public Cluster getCluster() {
		return getContext().cluster();
	}

}
