package com.kudaprabowo.UmaTrain

// EventModel.kt
data class CharacterData(
    val character_name: String,
    val event_types: List<EventType>
)

data class EventType(
    val type_name: String,
    val events: List<Event>
)

data class Event(
    val event_name: String,
    val options: List<Option>
)

data class Option(
    val choice: String,
    val effects: List<String>
)