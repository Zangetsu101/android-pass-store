// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.autofill

import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import com.zangetsu101.pass.MainActivity
import com.zangetsu101.pass.passstore.PassEntry
import com.zangetsu101.pass.passstore.PassStore
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.regex.Pattern
import javax.inject.Inject

@AndroidEntryPoint
class PassAndroidAutofillService : AutofillService() {
    @Inject lateinit var passStore: PassStore

    @Inject lateinit var autofillHistory: AutofillHistory

    private val scope = MainScope()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback,
    ) {
        // The read of the autofill history suspends, so the response goes back from a coroutine.
        val job = scope.launch { callback.onSuccess(buildFillResponse(request)) }
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    private suspend fun buildFillResponse(request: FillRequest): FillResponse? {
        val context = request.fillContexts.lastOrNull() ?: return null

        val structure = context.structure
        val packageName = structure.activityComponent.packageName

        if (packageName == applicationContext.packageName) return null

        val webDomain = findWebDomain(structure)
        val fillTarget = webDomain ?: packageName

        val inlineSpecs =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                request.inlineSuggestionsRequest?.inlinePresentationSpecs ?: emptyList()
            } else {
                emptyList()
            }

        val form = classifyForm(collectFormNodes(structure)) ?: return null

        return when (form) {
            is AutofillForm.Card -> buildCardFillResponse(fillTarget, inlineSpecs, form)
            is AutofillForm.Login -> buildLoginFillResponse(webDomain, packageName, fillTarget, inlineSpecs, form)
            is AutofillForm.Otp -> buildOtpFillResponse(webDomain, packageName, fillTarget, inlineSpecs, form)
        }
    }

    override fun onSaveRequest(
        request: SaveRequest,
        callback: SaveCallback,
    ) {
        callback.onSuccess()
    }

    private suspend fun buildLoginFillResponse(
        webDomain: String?,
        packageName: String,
        fillTarget: String,
        inlineSpecs: List<InlinePresentationSpec>,
        form: AutofillForm.Login,
    ): FillResponse {
        loadIndexIfEmpty()

        val loginTarget = if (webDomain != null) "web:$webDomain" else "app:$packageName"
        val candidates =
            autofillHistory.suggestLogins(
                loginTarget,
                fillTarget,
                resolveMatches(webDomain, packageName),
                passStore.index.value,
            )

        val datasets =
            candidates.mapIndexed { i, entry ->
                val spec = inlineSpecs.getOrNull(i) ?: inlineSpecs.lastOrNull()
                buildLockedDataset(loginTarget, entry, form, i, spec)
            }

        val createDataset =
            if (candidates.isEmpty()) {
                val folder = webDomain ?: packageName.split('.').asReversed().joinToString(".")
                buildCreateDataset("$folder/", loginTarget, form, inlineSpecs.firstOrNull())
            } else {
                null
            }

        val searchIndex = if (createDataset == null) datasets.size else 1
        val searchSpec = inlineSpecs.getOrNull(searchIndex) ?: inlineSpecs.lastOrNull()
        val searchDataset = buildSearchDataset(form, searchIndex, searchSpec, loginTarget, fillTarget)

        return FillResponse
            .Builder()
            .apply {
                datasets.forEach { addDataset(it) }
                createDataset?.let { addDataset(it) }
                addDataset(searchDataset)
            }.build()
    }

    private suspend fun buildOtpFillResponse(
        webDomain: String?,
        packageName: String,
        fillTarget: String,
        inlineSpecs: List<InlinePresentationSpec>,
        form: AutofillForm.Otp,
    ): FillResponse {
        loadIndexIfEmpty()

        val otpTarget = if (webDomain != null) "web:$webDomain" else "app:$packageName"
        val candidates =
            autofillHistory.suggestOtp(
                fillTarget = otpTarget,
                legacyFillTarget = fillTarget,
                matches = resolveMatches(webDomain, packageName),
                indexedEntries = passStore.index.value,
                webDomain = webDomain,
                packageName = packageName,
            )

        val datasets =
            candidates.mapIndexed { i, entry ->
                val spec = inlineSpecs.getOrNull(i) ?: inlineSpecs.lastOrNull()
                buildLockedDataset(otpTarget, entry, form, i, spec)
            }

        val searchIndex = datasets.size
        val searchSpec = inlineSpecs.getOrNull(searchIndex) ?: inlineSpecs.lastOrNull()
        val searchDataset = buildSearchDataset(form, searchIndex, searchSpec, otpTarget, fillTarget)

        return FillResponse
            .Builder()
            .apply {
                datasets.forEach { addDataset(it) }
                addDataset(searchDataset)
            }.build()
    }

    private suspend fun buildCardFillResponse(
        fillTarget: String,
        inlineSpecs: List<InlinePresentationSpec>,
        form: AutofillForm.Card,
    ): FillResponse {
        loadIndexIfEmpty()

        val candidates = autofillHistory.rank(fillTarget, passStore.index.value.filter { it.isCard })

        if (candidates.isEmpty()) {
            val dataset = buildCreateDataset("cards/", fillTarget, form, inlineSpecs.firstOrNull())
            return FillResponse.Builder().addDataset(dataset).build()
        }

        val datasets =
            candidates.mapIndexed { i, entry ->
                val spec = inlineSpecs.getOrNull(i) ?: inlineSpecs.lastOrNull()
                buildLockedDataset(fillTarget, entry, form, i, spec)
            }

        return FillResponse
            .Builder()
            .apply { datasets.forEach { addDataset(it) } }
            .build()
    }

    private fun resolveMatches(
        webDomain: String?,
        packageName: String,
    ): List<PassEntry> = if (webDomain != null) passStore.resolve(webDomain) else passStore.resolveByPackage(packageName)

    private fun buildLockedDataset(
        fillTarget: String,
        entry: PassEntry,
        form: AutofillForm,
        requestCode: Int,
        inlineSpec: InlinePresentationSpec?,
    ): android.service.autofill.Dataset {
        val label = "${entry.username}${entry.domain?.let { " ($it)" } ?: ""}"
        val authIntent =
            Intent(this, AutofillAuthActivity::class.java).apply {
                putExtra(AutofillAuthActivity.EXTRA_ENTRY_PATH, entry.path)
                putExtra(AutofillBaseActivity.EXTRA_FILL_TARGET, fillTarget)
                form.putInto(this)
            }
        val sender =
            PendingIntent.getActivity(this, requestCode, authIntent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return buildDataset(label, form.ids, sender, inlineSpec)
    }

    private fun buildSearchDataset(
        form: AutofillForm,
        requestCode: Int,
        inlineSpec: InlinePresentationSpec?,
        fillTarget: String,
        initialQuery: String,
    ): android.service.autofill.Dataset {
        val searchIntent =
            Intent(this, AutofillSearchActivity::class.java).apply {
                form.putInto(this)
                putExtra(AutofillSearchActivity.EXTRA_INITIAL_QUERY, initialQuery)
                putExtra(AutofillBaseActivity.EXTRA_FILL_TARGET, fillTarget)
            }
        val sender =
            PendingIntent.getActivity(this, requestCode, searchIntent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return buildDataset("search...", form.ids, sender, inlineSpec)
    }

    private suspend fun loadIndexIfEmpty() {
        if (passStore.index.value.isEmpty()) passStore.buildIndex()
    }

    private fun buildCreateDataset(
        initialPath: String,
        fillTarget: String,
        form: AutofillForm,
        inlineSpec: InlinePresentationSpec?,
    ): android.service.autofill.Dataset {
        val intent =
            Intent(this, AutofillCreateActivity::class.java).apply {
                // PendingIntent identity ignores extras, which contain the field IDs for this request.
                action = UUID.randomUUID().toString()
                putExtra(AutofillCreateActivity.EXTRA_INITIAL_PATH, initialPath)
                putExtra(AutofillBaseActivity.EXTRA_FILL_TARGET, fillTarget)
                form.putInto(this)
            }
        val sender = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_MUTABLE)
        return buildDataset("create entry", form.ids, sender, inlineSpec, filter = matchAnyText)
    }

    private fun buildDataset(
        label: String,
        ids: List<AutofillId>,
        sender: PendingIntent,
        inlineSpec: InlinePresentationSpec?,
        filter: Pattern? = null,
    ): android.service.autofill.Dataset {
        val presentation =
            RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
                setTextViewText(android.R.id.text1, label)
            }
        val inlinePresentation =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && inlineSpec != null) {
                buildInlinePresentation(label, inlineSpec)
            } else {
                null
            }
        return android.service.autofill.Dataset
            .Builder()
            .apply {
                // Field replaces these overloads in API 33. This app also supports earlier versions.
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && inlinePresentation != null) {
                    ids.forEach {
                        if (filter == null) {
                            setValue(it, AutofillValue.forText(""), presentation, inlinePresentation)
                        } else {
                            setValue(it, null, filter, presentation, inlinePresentation)
                        }
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && filter != null) {
                    ids.forEach { setValue(it, null, filter, presentation) }
                } else {
                    ids.forEach { setValue(it, AutofillValue.forText(""), presentation) }
                }
                setAuthentication(sender.intentSender)
            }.build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun buildInlinePresentation(
        label: String,
        spec: InlinePresentationSpec,
    ): InlinePresentation? {
        if (!UiVersions.getVersions(spec.style).contains(UiVersions.INLINE_UI_VERSION_1)) return null
        val attributionIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val content: UiVersions.Content =
            InlineSuggestionUi
                .newContentBuilder(attributionIntent)
                .setTitle(label)
                .build()
        return InlinePresentation(content.slice, spec, false)
    }

    private fun findWebDomain(structure: AssistStructure): String? {
        for (i in 0 until structure.windowNodeCount) {
            val found = findWebDomainInNode(structure.getWindowNodeAt(i).rootViewNode)
            if (found != null) return found
        }
        return null
    }

    private fun findWebDomainInNode(node: AssistStructure.ViewNode): String? {
        val domain = node.webDomain
        if (!domain.isNullOrBlank()) return domain
        for (i in 0 until node.childCount) {
            val found = findWebDomainInNode(node.getChildAt(i))
            if (found != null) return found
        }
        return null
    }

    private fun collectFormNodes(structure: AssistStructure): List<FormNode> =
        buildList {
            for (i in 0 until structure.windowNodeCount) {
                collectFormNodesInTree(structure.getWindowNodeAt(i).rootViewNode, this)
            }
        }

    private fun collectFormNodesInTree(
        node: AssistStructure.ViewNode,
        out: MutableList<FormNode>,
    ) {
        val id = node.autofillId
        if (id != null) {
            out +=
                FormNode(
                    id = id,
                    autofillHints = node.autofillHints?.toList().orEmpty(),
                    inputType = node.inputType,
                    htmlAttributes =
                        node.htmlInfo
                            ?.attributes
                            ?.map { it.first to it.second }
                            .orEmpty(),
                )
        }
        for (i in 0 until node.childCount) {
            collectFormNodesInTree(node.getChildAt(i), out)
        }
    }

    private companion object {
        val matchAnyText: Pattern = Pattern.compile("(?s).*")
    }
}
