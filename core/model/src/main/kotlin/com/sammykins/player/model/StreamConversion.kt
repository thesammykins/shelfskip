package com.sammykins.player.model

enum class ConversionRule { Compatibility, AutoQuality }

enum class ConversionPermission { Ask, On, Off }

data class StreamConversion(
    val compatibility: ConversionPermission = ConversionPermission.Ask,
    val autoQuality: ConversionPermission = ConversionPermission.Ask,
) {
    operator fun get(rule: ConversionRule) =
        when (rule) {
            ConversionRule.Compatibility -> compatibility
            ConversionRule.AutoQuality -> autoQuality
        }
}
