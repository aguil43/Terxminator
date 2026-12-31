package dev.terxminator.aurx

/**
 * Llaves públicas en las que confía la app, una línea `aurx-key-v1 …` por llave. Puede haber varias
 * para rotarlas. Sin ninguna, solo se aceptan índices con `--key`.
 */
val TRUSTED_KEYS: List<String> = listOf(
    "aurx-key-v1 61478ad7a8965358 tmYmHHd69HfkisusKNm7xNW6P5s04ldvGmj9QEHXlD0=",
    // La CI de aurx-ports: la usa solo para firmar ese repositorio.
    "aurx-key-v1 bf0f65e5c71ac721 9TkTs4Cj/M6/hTRMN8DDtMgMLIaBR82gw0k8fSHxPqE=",
)
