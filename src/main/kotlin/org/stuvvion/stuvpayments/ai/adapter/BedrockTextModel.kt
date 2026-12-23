package org.stuvvion.stuvpayments.ai.adapter

import java.net.URI
import java.time.Duration
import kotlinx.coroutines.future.await
import org.slf4j.LoggerFactory
import org.stuvvion.stuvpayments.ai.application.ModelReply
import org.stuvvion.stuvpayments.ai.application.TextModel
import org.stuvvion.stuvpayments.shared.domain.AiUnavailableException
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole

/** Amazon Bedrock (Converse) con el rol IAM del servidor, como StuvGraph: no hay claves en la configuración. Nunca se registran los textos. */
class BedrockTextModel(override val id: String, region: String, endpoint: String) : TextModel, AutoCloseable {
    private val log = LoggerFactory.getLogger(javaClass)
    private val client = BedrockRuntimeAsyncClient.builder().region(Region.of(region)).apply { if (endpoint.isNotBlank()) endpointOverride(URI.create(endpoint)) }
        .overrideConfiguration { it.apiCallTimeout(Duration.ofSeconds(40)) }.build()

    override suspend fun complete(system: String, user: String, maxTokens: Int, temperature: Float): ModelReply = try {
        val r = client.converse { c ->
            c.modelId(id).system({ it.text(system) }).messages({ it.role(ConversationRole.USER).content(ContentBlock.fromText(user)) })
                .inferenceConfig { it.maxTokens(maxTokens).temperature(temperature) }
        }.await()
        ModelReply(r.output()?.message()?.content().orEmpty().mapNotNull { it.text() }.joinToString(""), r.usage().inputTokens().toLong(), r.usage().outputTokens().toLong())
    } catch (e: SdkException) {
        log.warn("bedrock failed: {} {}", e.javaClass.simpleName, e.message)
        throw AiUnavailableException("model call failed")
    }

    override fun close() = client.close()
}
