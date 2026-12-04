package com.approok.core.utils;

/** Terminal escape codes used for formatting and cursor control. */
public class ANSI {

	/** Creates the holder for ANSI escape sequence constants. */
	public ANSI() {
	}
	  /** Ansi reset. */
	  public static final String ANSI_RESET  = "\u001B[0m";
	  /** Ansi home. */
	  public static final String ANSI_HOME  = "\u001B[H";
	  
	  /** Ansi black. */
	  public static final String ANSI_BLACK  = "\u001B[30m";
	  /** Ansi red. */
	  public static final String ANSI_RED    = "\u001B[31m";
	  /** Ansi green. */
	  public static final String ANSI_GREEN  = "\u001B[32m";
	  /** Ansi yellow. */
	  public static final String ANSI_YELLOW = "\u001B[33m";
	  /** Ansi blue. */
	  public static final String ANSI_BLUE   = "\u001B[34m";
	  /** Ansi purple. */
	  public static final String ANSI_PURPLE = "\u001B[35m";
	  /** Ansi cyan. */
	  public static final String ANSI_CYAN   = "\u001B[36m";
	  /** Ansi white. */
	  public static final String ANSI_WHITE  = "\u001B[37m";

	  /** Ansi bright black. */
	  public static final String ANSI_BRIGHT_BLACK  = "\u001B[90m";
	  /** Ansi bright red. */
	  public static final String ANSI_BRIGHT_RED    = "\u001B[91m";
	  /** Ansi bright green. */
	  public static final String ANSI_BRIGHT_GREEN  = "\u001B[92m";
	  /** Ansi bright yellow. */
	  public static final String ANSI_BRIGHT_YELLOW = "\u001B[93m";
	  /** Ansi bright blue. */
	  public static final String ANSI_BRIGHT_BLUE   = "\u001B[94m";
	  /** Ansi bright purple. */
	  public static final String ANSI_BRIGHT_PURPLE = "\u001B[95m";
	  /** Ansi bright cyan. */
	  public static final String ANSI_BRIGHT_CYAN   = "\u001B[96m";
	  /** Ansi bright white. */
	  public static final String ANSI_BRIGHT_WHITE  = "\u001B[97m";

	  /** Foregrounds. */
	  public static final String[] FOREGROUNDS = {
	    ANSI_BLACK, ANSI_RED, ANSI_GREEN, ANSI_YELLOW,
	    ANSI_BLUE, ANSI_PURPLE, ANSI_CYAN, ANSI_WHITE,
	    ANSI_BRIGHT_BLACK, ANSI_BRIGHT_RED, ANSI_BRIGHT_GREEN, ANSI_BRIGHT_YELLOW,
	    ANSI_BRIGHT_BLUE, ANSI_BRIGHT_PURPLE, ANSI_BRIGHT_CYAN, ANSI_BRIGHT_WHITE 
	  };

	  /** Ansi bg black. */
	  public static final String ANSI_BG_BLACK  = "\u001B[40m";
	  /** Ansi bg red. */
	  public static final String ANSI_BG_RED    = "\u001B[41m";
	  /** Ansi bg green. */
	  public static final String ANSI_BG_GREEN  = "\u001B[42m";
	  /** Ansi bg yellow. */
	  public static final String ANSI_BG_YELLOW = "\u001B[43m";
	  /** Ansi bg blue. */
	  public static final String ANSI_BG_BLUE   = "\u001B[44m";
	  /** Ansi bg purple. */
	  public static final String ANSI_BG_PURPLE = "\u001B[45m";
	  /** Ansi bg cyan. */
	  public static final String ANSI_BG_CYAN   = "\u001B[46m";
	  /** Ansi bg white. */
	  public static final String ANSI_BG_WHITE  = "\u001B[47m";

	  /** Ansi bright bg black. */
	  public static final String ANSI_BRIGHT_BG_BLACK  = "\u001B[100m";
	  /** Ansi bright bg red. */
	  public static final String ANSI_BRIGHT_BG_RED    = "\u001B[101m";
	  /** Ansi bright bg green. */
	  public static final String ANSI_BRIGHT_BG_GREEN  = "\u001B[102m";
	  /** Ansi bright bg yellow. */
	  public static final String ANSI_BRIGHT_BG_YELLOW = "\u001B[103m";
	  /** Ansi bright bg blue. */
	  public static final String ANSI_BRIGHT_BG_BLUE   = "\u001B[104m";
	  /** Ansi bright bg purple. */
	  public static final String ANSI_BRIGHT_BG_PURPLE = "\u001B[105m";
	  /** Ansi bright bg cyan. */
	  public static final String ANSI_BRIGHT_BG_CYAN   = "\u001B[106m";
	  /** Ansi bright bg white. */
	  public static final String ANSI_BRIGHT_BG_WHITE  = "\u001B[107m";
}
