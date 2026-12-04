package com.approok.web;

/**
 * Defines a controller that the web runtime can attach to an application. Extend
 * {@link AbstractController} to use the standard response and logging helpers.
 *
 * @author muharrem ugurelli
 */
public interface HttpController {

	/** Handles the deployed operation for this HTTP controller. */
	public void deployed();

	/** Releases resources associated with this HTTP controller. */
	public void dispose();
}
