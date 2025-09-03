package com.kudaprabowo.UmaTrain

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ResultActivity : AppCompatActivity() {

    private val jsonLoader by lazy { JsonLoader(this) }
    private val allEvents = mutableListOf<Event>()
    private var eventsLoaded = false

    // UI elements
    private lateinit var ocrTextView: TextView
    private lateinit var eventNameTextView: TextView
    private lateinit var optionsTitleTextView: TextView
    private lateinit var optionsContainer: LinearLayout
    private lateinit var noMatchTextView: TextView
    private lateinit var loadingTextView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_result)

        // Initialize UI elements
        ocrTextView = findViewById(R.id.ocrTextView)
        eventNameTextView = findViewById(R.id.eventNameTextView)
        optionsTitleTextView = findViewById(R.id.optionsTitleTextView)
        optionsContainer = findViewById(R.id.optionsContainer)
        noMatchTextView = findViewById(R.id.noMatchTextView)
        loadingTextView = findViewById(R.id.loadingTextView)

        Log.d("ResultActivity", "onCreate called")
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Log.d("ResultActivity", "onNewIntent called")
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val ocrText = intent?.getStringExtra("ocr_result") ?: ""
        Log.d("ResultActivity", "Handling intent with OCR text: '$ocrText'")

        showText(ocrText)

        if (ocrText.isNotEmpty()) {
            loadEventsAndFindMatch(ocrText)
        } else {
            showNoMatch()
        }
    }

    private fun loadEventsAndFindMatch(ocrText: String) {
        Log.d("ResultActivity", "loadEventsAndFindMatch: $ocrText")

        if (eventsLoaded) {
            findMatchingEvent(ocrText)
            return
        }

        showLoading(true)

        CoroutineScope(Dispatchers.IO).launch {
            try {
                loadAllEvents()
                withContext(Dispatchers.Main) {
                    eventsLoaded = true
                    showLoading(false)
                    findMatchingEvent(ocrText)
                }
            } catch (e: Exception) {
                Log.e("ResultActivity", "Error loading events", e)
                withContext(Dispatchers.Main) {
                    showLoading(false)
                    showError("Failed to load event data: ${e.message}")
                }
            }
        }
    }

    private fun loadAllEvents() {
        if (allEvents.isNotEmpty()) return // Already loaded

        val files = listOf("character.json", "support.json", "career.json")
        files.forEach { fileName ->
            try {
                val events = jsonLoader.loadEventsFromAsset(fileName)
                events.forEach { character ->
                    character.event_types.forEach { type ->
                        allEvents.addAll(type.events)
                    }
                }
                Log.d("ResultActivity", "Loaded ${events.size} characters from $fileName")
            } catch (e: Exception) {
                Log.e("ResultActivity", "Error loading $fileName", e)
            }
        }
        Log.d("ResultActivity", "Total events loaded: ${allEvents.size}")
    }

    private fun findMatchingEvent(ocrText: String) {
        Log.d("ResultActivity", "findMatchingEvent: '$ocrText'")

        if (ocrText.trim().isEmpty()) {
            showNoMatch()
            return
        }

        if (allEvents.isEmpty()) {
            showError("No event data available")
            return
        }

        val query = cleanText(ocrText.trim())
        Log.d("OCR_TEXT", "Query: '$query'")
        Log.d("EVENT_COUNT", "Searching through ${allEvents.size} events")

        // Clean all event names for consistent matching
        val cleanedEvents = allEvents.map { event ->
            val cleanedName = cleanText(event.event_name)
            Pair(event, cleanedName)
        }

        // First try exact matching with cleaned names
        val exactMatch = cleanedEvents.firstOrNull { (_, cleanedName) ->
            cleanedName == query
        }?.first

        if (exactMatch != null) {
            Log.d("MATCH_DEBUG", "Exact match: ${exactMatch.event_name}")
            showMatchResult(exactMatch)
            return
        }

        // Then try contains matching
        val containsMatch = cleanedEvents.firstOrNull { (_, cleanedName) ->
            cleanedName.contains(query) || query.contains(cleanedName)
        }?.first

        if (containsMatch != null) {
            Log.d("MATCH_DEBUG", "Contains match: ${containsMatch.event_name}")
            showMatchResult(containsMatch)
            return
        }

        // Then try word-based matching
        val wordMatch = cleanedEvents.firstOrNull { (event, cleanedName) ->
            val isMatch = strictWordMatch(cleanedName, query)
            if (isMatch) {
                Log.d("WORD_MATCH", "Word match: ${event.event_name}")
            }
            isMatch
        }?.first

        if (wordMatch != null) {
            showMatchResult(wordMatch)
            return
        }

        // Show closest matches for debugging
        logClosestMatches(query, cleanedEvents)
        showNoMatch()
    }

    private fun logClosestMatches(query: String, cleanedEvents: List<Pair<Event, String>>) {
        // Find top 5 closest matches for debugging
        val matches = cleanedEvents.map { (event, cleanedName) ->
            val similarity = calculateSimilarity(cleanedName, query)
            Pair(event, similarity)
        }.sortedByDescending { it.second }.take(5)

        Log.d("CLOSEST_MATCHES", "Top 5 closest matches for '$query':")
        matches.forEach { (event, similarity) ->
            Log.d("CLOSEST_MATCHES", "${event.event_name} (similarity: $similarity)")
        }
    }

    private fun calculateSimilarity(text1: String, text2: String): Double {
        if (text1.isEmpty() || text2.isEmpty()) return 0.0

        val words1 = text1.split(" ").toSet()
        val words2 = text2.split(" ").toSet()

        val intersection = words1.intersect(words2).size
        val union = words1.union(words2).size

        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    private fun cleanText(text: String): String {
        return text
            .lowercase()
            .replace(Regex("[^a-zA-Z0-9\\s]"), "") // Remove all special characters
            .replace(Regex("\\s+"), " ") // Normalize spaces
            .trim()
    }

    private fun strictWordMatch(name: String, query: String): Boolean {
        val nameWords = name.split("\\s+".toRegex()).filter { it.length > 2 }
        val queryWords = query.split("\\s+".toRegex()).filter { it.length > 2 }

        if (nameWords.isEmpty() || queryWords.isEmpty()) return false

        // Count how many query words appear in the event name
        val matchingWords = queryWords.count { queryWord ->
            nameWords.any { nameWord -> nameWord == queryWord }
        }

        // Require at least 50% of query words to match
        return matchingWords >= (queryWords.size / 2)
    }

    private fun showMatchResult(event: Event) {
        Log.d("ResultActivity", "Showing match: ${event.event_name}")

        // Update UI with the matched event
        eventNameTextView.text = event.event_name
        optionsTitleTextView.isVisible = true
        optionsContainer.isVisible = true

        // Clear previous options
        optionsContainer.removeAllViews()

        // Add each option to the UI
        event.options.forEach { option ->
            val optionView = LayoutInflater.from(this).inflate(R.layout.item_option, optionsContainer, false)
            val choiceTextView = optionView.findViewById<TextView>(R.id.choiceTextView)
            val effectsTextView = optionView.findViewById<TextView>(R.id.effectsTextView)

            choiceTextView.text = option.choice

            effectsTextView.text = option.effects.joinToString("\n") { effect ->
                " - ${effect}"
            }

            optionsContainer.addView(optionView)
        }

        // Hide no match message
        noMatchTextView.isVisible = false

        Toast.makeText(this, "Match: ${event.event_name}", Toast.LENGTH_LONG).show()
        Log.d("MATCH", "Match: ${event.event_name}")
    }

    private fun showNoMatch() {
        Log.d("ResultActivity", "Showing no match")

        // Update UI to show no match
        eventNameTextView.text = "No matching event found"
        optionsTitleTextView.isVisible = false
        optionsContainer.isVisible = false
        optionsContainer.removeAllViews()
        noMatchTextView.isVisible = true

        Toast.makeText(this, "No matching event found", Toast.LENGTH_LONG).show()
    }

    private fun showError(message: String) {
        Log.d("ResultActivity", "Showing error: $message")

        eventNameTextView.text = "Error"
        optionsTitleTextView.isVisible = false
        optionsContainer.isVisible = false
        optionsContainer.removeAllViews()
        noMatchTextView.text = message
        noMatchTextView.isVisible = true
    }

    private fun showLoading(show: Boolean) {
        Log.d("ResultActivity", "Show loading: $show")

        loadingTextView.isVisible = show
        if (show) {
            eventNameTextView.isVisible = false
            optionsTitleTextView.isVisible = false
            optionsContainer.isVisible = false
            noMatchTextView.isVisible = false
        } else {
            eventNameTextView.isVisible = true
            noMatchTextView.isVisible = true
        }
    }

    private fun showText(text: String) {
        Log.d("ResultActivity", "Showing OCR text: $text")
        ocrTextView.text = text
    }
}