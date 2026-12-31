package dev.terxminator.aurx

/**
 * Una llave pública en la que confía la app: [line] es `aurx-key-v1 …`. Si [repository] no es null, solo vale
 * para el índice que se llama así.
 */
class TrustedKey(val line: String, val repository: String? = null)

private const val AURX_PORTS = "aurx-ports"

/** Puede haber varias llaves para rotarlas. */
val TRUSTED_KEYS: List<TrustedKey> = listOf(
    TrustedKey("aurx-key-v1 61478ad7a8965358 tmYmHHd69HfkisusKNm7xNW6P5s04ldvGmj9QEHXlD0="),
    // La CI de aurx-ports: está en GitHub, así que no puede avalar otro repositorio.
    TrustedKey("aurx-key-v1 bf0f65e5c71ac721 9TkTs4Cj/M6/hTRMN8DDtMgMLIaBR82gw0k8fSHxPqE=", AURX_PORTS),
)

/** https://github.com/aguil43/aurx-ports */
val DEFAULT_REPOSITORY = Repository(AURX_PORTS, "https://aguil43.github.io/aurx-ports/index.json")
