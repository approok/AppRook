package com.approok.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a controller for annotation-based route registration. Set the controller's base path here
 * and annotate its route methods with {@link ServiceMethod}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Service {
	/**
	 * Returns the controller path prefix used when registering its methods.
	 *
	 * @return controller prefix, or an empty string to use the application root
	 */
	public String rootPath() default ""; 
	/**
	 * Returns the controller version metadata.
	 *
	 * @return configured version string
	 */
	public String version() default "Version not set - Use the @Service(version=\"0.0.1\") annontion to set version on the Controller implementation" ;
}
