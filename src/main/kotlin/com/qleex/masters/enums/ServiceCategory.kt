package com.qleex.masters.enums

enum class ServiceCategory(val displayName: String, val sortOrder: Int) {
    HAIR("Волосы", 1),
    NAILS("Ногти", 2),
    MAKEUP("Макияж", 3),
    BROWS_LASHES("Брови и ресницы", 4),
    MASSAGE("Массаж", 5),
    SKINCARE("Уход за кожей", 6),
    HAIR_REMOVAL("Депиляция/эпиляция", 7),
    OTHER("Другое", 99),
}
