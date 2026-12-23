package org.stuvvion.stuvpayments.shared.domain

/** Errores de negocio. El adaptador web los traduce a HTTP. */
sealed class CollectException(message: String) : RuntimeException(message)

class NotFoundException(message: String) : CollectException(message)
class ConflictException(message: String) : CollectException(message)
class InvalidInputException(message: String) : CollectException(message)
class ForbiddenOperationException(message: String) : CollectException(message)
/** La organización no tiene tokens de IA suficientes. */
class InsufficientTokensException : CollectException("not enough AI tokens")
/** El modelo de IA no respondió o respondió algo inutilizable. */
class AiUnavailableException(message: String) : CollectException(message)
/** Nuvei no respondió o rechazó la solicitud. */
class ProviderException(message: String) : CollectException(message)
