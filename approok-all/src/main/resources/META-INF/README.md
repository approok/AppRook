# AppRook All

Add `com.approok:approok-all` as a Maven dependency to use all AppRook runtime
modules and provider adapters from the same release. Maven resolves each
module as a separate JAR.

To route SLF4J logs, add the SLF4J 2 provider used by your application.

This aggregate has no Java source or API of its own. For implementation
sources and API documentation, use the corresponding module artifacts.
The examples are available separately as `com.approok:approok-examples`
and `com.approok:approok-rabbitmq-example`.

Some runtime JARs carry legacy classes in the `examples` package.
`examples.RestAPIProg` has multiple implementations on the aggregate
classpath. Use the dedicated examples artifacts for supported demonstrations.
