package hearth.android.feature.contacts

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument

object ContactsRoutes {
    const val LIST = "contacts"
    const val CONTACT = "contacts/c/{uid}"
    const val NEW = "contacts/new"
    const val EDIT = "contacts/edit/{uid}"
    const val TRASH = "contacts/trash"
    /** 0.16.0: the phone's contacts into Hearth (legacy=1: the ones an earlier version kept on this phone only). */
    const val PHONE_IMPORT = "contacts/phone-import?legacy={legacy}"
    fun phoneImport(legacy: Boolean = false) = "contacts/phone-import?legacy=${if (legacy) 1 else 0}"
    fun contact(uid: String) = "contacts/c/${Uri.encode(uid)}"
    fun edit(uid: String) = "contacts/edit/${Uri.encode(uid)}"
}

/**
 * The contacts tab's routes inside the home graph. [onMail] opens the mail compose screen addressed to one address
 * (the app's mail tab; a mailto: intent when the suite has no mail); [invites] is the active account's invite icon.
 */
fun NavGraphBuilder.contactsGraph(
    nav: NavController, repo: () -> ContactsRepository, onMail: (String) -> Unit, invites: (@Composable () -> Unit)? = null,
    /** 0.16.0: the app's background job that sends the confirmed upload (WorkManager), and its cancel. */
    startUpload: () -> Unit = {}, stopUpload: () -> Unit = {},
) {
    composable(ContactsRoutes.LIST) { ContactsListScreen(repo(), onOpen = { nav.navigate(ContactsRoutes.contact(it)) }, onNew = { nav.navigate(ContactsRoutes.NEW) }, onTrash = { nav.navigate(ContactsRoutes.TRASH) }, invites = invites,
        onPhoneImport = { legacy -> nav.navigate(ContactsRoutes.phoneImport(legacy)) }) }
    composable(ContactsRoutes.PHONE_IMPORT, arguments = listOf(navArgument("legacy") { type = NavType.StringType; defaultValue = "0" })) { e ->
        PhoneImportScreen(repo(), onBack = { nav.popBackStack() }, startUpload = startUpload, stopUpload = stopUpload, legacy = e.arguments?.getString("legacy") == "1")
    }
    composable(ContactsRoutes.TRASH) { ContactsTrashScreen(repo(), onBack = { nav.popBackStack() }) }
    composable(ContactsRoutes.NEW) { ContactEditScreen(repo(), null, onDone = { uid -> nav.popBackStack(); if (uid != null) nav.navigate(ContactsRoutes.contact(uid)) }) }
    composable(ContactsRoutes.CONTACT, arguments = listOf(navArgument("uid") { type = NavType.StringType })) { e ->
        val uid = e.arguments?.getString("uid") ?: ""
        ContactScreen(repo(), uid, onBack = { nav.popBackStack() }, onEdit = { nav.navigate(ContactsRoutes.edit(it)) }, onMail = onMail)
    }
    composable(ContactsRoutes.EDIT, arguments = listOf(navArgument("uid") { type = NavType.StringType })) { e ->
        ContactEditScreen(repo(), e.arguments?.getString("uid"), onDone = { nav.popBackStack() })
    }
}
