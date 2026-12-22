package com.personal.nova.nlu

/** What Nova understands by itself. Shown in the app, and given to Claude so it can put other wordings into these forms. */
object Examples {
    val groups: List<Pair<String, List<String>>> = listOf(
        "Calls and messages" to listOf(
            "Call Mom", "Call Sam on speaker", "Answer the phone", "Hang up", "Text Sam saying I'm on my way",
            "Send a WhatsApp to Sam saying I'm on my way", "Email Sam saying the report is ready", "What's Sam's number",
        ),
        "Apps and web" to listOf(
            "Open YouTube", "Uninstall Facebook", "Search YouTube for guitar lessons", "Search Amazon for headphones",
            "Search the web for pasta recipes", "Go to wikipedia dot org", "Navigate to the airport", "Take a photo", "Record a video",
        ),
        "Music" to listOf("Play Adele on Spotify", "Play some jazz", "Pause the music", "Next song", "Previous song"),
        "Time and calendar" to listOf(
            "Set an alarm for 7 AM every weekday", "Set a timer for 10 minutes", "Cancel the timer", "Remind me at 6 PM to buy milk",
            "Read my reminders", "What's on my calendar tomorrow", "Add dentist to my calendar on Friday at 3 PM", "Take a note saying the door code is 42", "Read my notes",
        ),
        "Phone settings" to listOf(
            "Turn on the flashlight", "Set the volume to 50 percent", "Turn the brightness up", "Put my phone on silent", "Put my phone on vibrate", "Turn on do not disturb",
            "Turn off Wi-Fi", "Turn on Bluetooth", "Turn on mobile data", "Turn on airplane mode", "Turn on battery saver", "Turn on dark mode", "Open display settings",
        ),
        "On the screen" to listOf(
            "Go back", "Go home", "Scroll down", "Tap Send", "Type hello", "Read the screen", "Take a screenshot", "Lock my phone",
            "Read my notifications", "Clear my notifications",
        ),
        "Permissions" to listOf("Which apps can use my microphone", "What permissions does Chrome have", "Stop Chrome from using my location"),
        "Quick answers" to listOf("What time is it", "How much battery is left", "How much storage is left", "Am I online", "What is 12 times 7", "Flip a coin", "Roll a dice"),
    )
}
