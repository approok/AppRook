package examples;

/**
 * Console progress-display experiment. The entry point prints a progress bar with a 20-millisecond delay between updates.
 */
public class CipherProg {

	/** Creates the example entry point for the console progress display. */
	public CipherProg() {
	}

	/**
	 * Runs the cipher prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		 try {
		      for (double progressPercentage = 0.0; progressPercentage < 1.0; progressPercentage += 0.01) {
		        updateProgress(progressPercentage);
		        Thread.sleep(20);
		      }
		    } catch (InterruptedException e) {


		} catch (Exception e) {
			e.printStackTrace();
		}

	}
	
	  static void updateProgress(double progressPercentage) {
		    final int width = 50; // progress bar width in chars

		    
		    
		    System.out.print("\rdd[");
		    int i = 0;
		    for (; i <= (int)(progressPercentage*width); i++) {
		      System.out.print("#");
		    }
		    for (; i < width; i++) {
		      System.out.print(" ");
		    }
		    System.out.print("]");
		  }
}
