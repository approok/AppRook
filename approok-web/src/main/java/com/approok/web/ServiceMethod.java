package com.approok.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Maps a controller method to an HTTP route. Set the verb and a path relative
 *to its {@link Service} root, and supply the authority rule the route should
 *apply. The application reads this annotation when it registers the controller.
 *
 * @author Muharrem U�urelli
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ServiceMethod {
	/** {@return the HTTP verb this handler accepts} */
	public HttpMethod method() default HttpMethod.GET;

	/**
	 * Returns the path to add to the controller route prefix.
	 *
	 * @return path declared for the annotated controller method
	 */
	public String path() default "";

	/** {@return the authority rule applied to the route} */
	public String authorities() default "*";

}
