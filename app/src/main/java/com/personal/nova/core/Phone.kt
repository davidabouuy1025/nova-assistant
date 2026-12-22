package com.personal.nova.core

import com.personal.nova.nlu.Command

data class Contact(val name: String, val number: String, val isMobile: Boolean = false)
data class InstalledApp(val label: String, val packageName: String)

/** Everything the brain needs from the phone. Tests replace it with a fake. */
interface Phone {
    fun contacts(): List<Contact>
    fun apps(): List<InstalledApp>

    /** Contacts that have an email address, with the address in place of the number. */
    fun emails(): List<Contact>

    /** Why this command can't run right now, as a sentence to speak. Null when it can. */
    fun blocker(command: Command): String?

    /** Whether calls and texts must be confirmed first. */
    val confirmsFirst: Boolean

    /** Does it, and returns the sentence to speak. */
    fun perform(command: Command): String
}
