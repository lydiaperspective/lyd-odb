package com.lyd.odb

import android.app.DatePickerDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private enum class MaintenanceView(val label: String) { PENDING("Pending"), ARCHIVED("Archived"), SERVICE("Service logs") }
private fun localDate(time: Instant) = time.atZone(ZoneId.systemDefault()).toLocalDate().toString()

@Composable
internal fun MaintenanceScreen(store: MaintenanceStore, draft: MaintenanceRecord?, consumeDraft: () -> Unit, message: (String) -> Unit) {
    val records by store.records.collectAsState()
    var view by rememberSaveable { mutableStateOf(MaintenanceView.PENDING) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<MaintenanceRecord?>(null) }
    var deleting by remember { mutableStateOf<MaintenanceRecord?>(null) }
    val selected = records.firstOrNull { it.id == selectedId }
    LaunchedEffect(draft) {
        if (draft != null) { view = MaintenanceView.PENDING; selectedId = null; editing = draft; consumeDraft() }
    }
    if (editing != null) {
        val record = checkNotNull(editing)
        key(record.id) {
            MaintenanceEditor(record, cancel = { editing = null }, save = { updated ->
                runCatching {
                    // A record may have acquired photos after the editor was opened.
                    val latest = store.records.value.firstOrNull { it.id == updated.id }
                    store.save(updated.copy(photos = latest?.photos ?: updated.photos))
                }.onSuccess {
                    editing = null; selectedId = updated.id
                    view = when { updated.pending -> MaintenanceView.PENDING; updated.kind == MaintenanceKind.ORDER -> MaintenanceView.ARCHIVED; else -> MaintenanceView.SERVICE }
                }.onFailure { message("Could not save: ${it.message}") }
            })
        }
    } else if (selected != null) {
        MaintenanceDetail(selected, store, back = { selectedId = null }, edit = { editing = selected },
            delete = { deleting = selected }, complete = { date, km ->
                runCatching { store.save(selected.complete(date, km)) }.onSuccess { view = MaintenanceView.ARCHIVED }
                    .onFailure { message("Could not complete order: ${it.message}") }
            }, message = message)
    } else {
        val filtered = when (view) {
            MaintenanceView.PENDING -> records.filter { it.pending }
            MaintenanceView.ARCHIVED -> records.filter { it.kind == MaintenanceKind.ORDER && !it.pending }.sortedByDescending { it.completedAt }
            MaintenanceView.SERVICE -> records.filter { it.kind == MaintenanceKind.SERVICE }.sortedByDescending { it.serviceDate }
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { Text("Maintenance", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { editing = MaintenanceRecord(kind = MaintenanceKind.ORDER, title = "") }, modifier = Modifier.weight(1f)) { Text("+ New order") }
                    OutlinedButton(onClick = {
                        editing = MaintenanceRecord(kind = MaintenanceKind.SERVICE, title = "", serviceDate = LocalDate.now())
                    }, modifier = Modifier.weight(1f)) { Text("+ Service log") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    MaintenanceView.entries.forEach { option ->
                        FilterChip(selected = view == option, onClick = { view = option }, label = { Text(option.label, maxLines = 1) })
                    }
                }
            }
            if (filtered.isEmpty()) item { Text(when (view) {
                MaintenanceView.PENDING -> "No pending orders. Create one here or from a warning or fault code."
                MaintenanceView.ARCHIVED -> "Completed orders are archived here."
                MaintenanceView.SERVICE -> "Log oil changes and other completed repairs here."
            }, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(filtered, key = { it.id }) { r ->
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().clickable { selectedId = r.id }) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(r.title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text(if (r.pending) "Pending" else "Done", color = if (r.pending) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                        }
                        Text((r.serviceDate?.toString() ?: localDate(r.created)) + (r.odometerKm?.let { " • $it km" } ?: ""), style = MaterialTheme.typography.bodySmall)
                        Text("${r.parts.size} parts • ${r.photos.size} photos • ${MaintenanceMoney.format(r.totalCents, r.currency)}" +
                            if (r.unpricedParts > 0) " + unpriced" else "", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        r.source?.let { Text(it.reference, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        }
    }
    deleting?.let { r ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete maintenance record?") },
            text = { Text("“${r.title}” and its attached photos will be permanently removed.") },
            confirmButton = { TextButton(onClick = {
                runCatching { store.delete(r.id) }.onSuccess { selectedId = null }.onFailure { message("Delete failed: ${it.message}") }
                deleting = null
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
    }
}

@Composable
private fun MaintenanceEditor(record: MaintenanceRecord, cancel: () -> Unit, save: (MaintenanceRecord) -> Unit) {
    var title by rememberSaveable { mutableStateOf(record.title) }
    var notes by rememberSaveable { mutableStateOf(record.notes) }
    var date by rememberSaveable { mutableStateOf(record.serviceDate?.toString().orEmpty()) }
    var km by rememberSaveable { mutableStateOf(record.odometerKm?.toString().orEmpty()) }
    var currency by rememberSaveable { mutableStateOf(record.currency) }
    var labor by rememberSaveable { mutableStateOf(MaintenanceMoney.decimal(record.laborCents)) }
    var other by rememberSaveable { mutableStateOf(MaintenanceMoney.decimal(record.otherCents)) }
    var parts by remember { mutableStateOf(record.parts) }
    var partDialog by remember { mutableStateOf(false) }
    var partEditing by remember { mutableStateOf<PartLine?>(null) }
    val needsServiceDetails = !record.pending
    val parsedDate = parseDate(date)
    val parsedKm = parseKm(km)
    val validDate = (date.isBlank() && !needsServiceDetails) || parsedDate != null
    val validKm = (km.isBlank() && !needsServiceDetails) || parsedKm != null
    val laborCents = if (labor.isBlank()) 0L else MaintenanceMoney.parse(labor)
    val otherCents = if (other.isBlank()) 0L else MaintenanceMoney.parse(other)
    val validCurrency = currency.matches(Regex("[A-Z]{3}"))
    val valid = title.isNotBlank() && validDate && validKm && validCurrency && laborCents != null && otherCents != null
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = cancel) { Text("Cancel") }
            Text(if (record.kind == MaintenanceKind.ORDER) "Order" else "Service log", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Button(enabled = valid, onClick = {
                save(record.copy(title = title.trim(), notes = notes, serviceDate = parsedDate, odometerKm = parsedKm,
                    currency = currency, parts = parts, laborCents = checkNotNull(laborCents), otherCents = checkNotNull(otherCents)))
            }) { Text("Save") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title, { title = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true)
            OutlinedTextField(notes, { notes = it.take(20_000) }, Modifier.fillMaxWidth(), label = { Text("Notes / work needed") }, minLines = 3)
            record.source?.let { SourceCard(it) }
            DateField(date, { date = it }, if (needsServiceDetails) "Service date" else "Planned date (optional)", !validDate)
            OutlinedTextField(km, { km = it.filter(Char::isDigit).take(7) }, Modifier.fillMaxWidth(),
                label = { Text(if (needsServiceDetails) "Odometer (km)" else "Odometer (km, optional)") }, singleLine = true, isError = !validKm,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Parts & costs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(enabled = parts.size < 1000, onClick = { partEditing = null; partDialog = true }) { Text("+ Add part") }
            }
            OutlinedTextField(currency, { currency = it.uppercase().filter { c -> c in 'A'..'Z' }.take(3) }, Modifier.fillMaxWidth(),
                label = { Text("Currency (e.g. CAD)") }, singleLine = true, isError = !validCurrency)
            parts.forEach { p ->
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontWeight = FontWeight.SemiBold)
                            Text("${p.quantity} × " + (p.unitCents?.let { MaintenanceMoney.format(it, currency) } ?: "Unpriced"))
                            p.totalCents?.let { Text(MaintenanceMoney.format(it, currency), color = MaterialTheme.colorScheme.primary) }
                            if (p.link.isNotBlank()) Text("Link saved", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { partEditing = p; partDialog = true }) { Text("Edit") }
                        TextButton(onClick = { parts = parts.filterNot { it.id == p.id } }) { Text("Remove") }
                    }
                }
            }
            OutlinedTextField(labor, { labor = it.take(14) }, Modifier.fillMaxWidth(), label = { Text("Labour cost") }, singleLine = true,
                isError = laborCents == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(other, { other = it.take(14) }, Modifier.fillMaxWidth(), label = { Text("Other costs (tax, shipping, fees)") }, singleLine = true,
                isError = otherCents == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            CostSummary(parts.sumOf { it.totalCents ?: 0L }, laborCents ?: 0L, otherCents ?: 0L, currency, parts.count { it.unitCents == null })
            Text("Save the record to attach photos.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
        }
    }
    if (partDialog) PartDialog(partEditing, currency, { partDialog = false }) { p ->
        parts = if (partEditing == null) parts + p else parts.map { if (it.id == p.id) p else it }
        partDialog = false
    }
}

@Composable
private fun PartDialog(existing: PartLine?, currency: String, dismiss: () -> Unit, save: (PartLine) -> Unit) {
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var link by remember { mutableStateOf(existing?.link.orEmpty()) }
    var qty by remember { mutableStateOf((existing?.quantity ?: 1).toString()) }
    var price by remember { mutableStateOf(existing?.unitCents?.let(MaintenanceMoney::decimal).orEmpty()) }
    val quantity = qty.toIntOrNull()?.takeIf { it in 1..999 }
    val cost = MaintenanceMoney.parse(price)
    val validLink = validPartsLink(link.trim())
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (existing == null) "Add part" else "Edit part") }, text = {
        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it.take(200) }, label = { Text("Part name / number") }, singleLine = true)
            OutlinedTextField(link, { link = it.take(2000) }, label = { Text("Product link (optional)") }, isError = !validLink, singleLine = true,
                supportingText = { if (!validLink) Text("Use a full http:// or https:// link") })
            OutlinedTextField(qty, { qty = it.take(3).filter(Char::isDigit) }, label = { Text("Quantity") }, singleLine = true,
                isError = quantity == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(price, { price = it.take(14) }, label = { Text("Unit price ($currency)") }, singleLine = true,
                isError = price.isNotBlank() && cost == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                supportingText = { Text("Leave blank if not yet priced") })
            if (cost != null && quantity != null) Text("Line total: ${MaintenanceMoney.format(cost * quantity, currency)}")
        }
    }, confirmButton = { Button(enabled = name.isNotBlank() && quantity != null && validLink && (price.isBlank() || cost != null), onClick = {
        save((existing ?: PartLine(name = name)).copy(name = name.trim(), link = link.trim(), quantity = checkNotNull(quantity), unitCents = cost))
    }) { Text("Save part") } }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

@Composable
private fun MaintenanceDetail(r: MaintenanceRecord, store: MaintenanceStore, back: () -> Unit, edit: () -> Unit,
                              delete: () -> Unit, complete: (LocalDate, Long) -> Unit, message: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var finish by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<String?>(null) }
    var remove by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val available = (100 - r.photos.size).coerceAtLeast(0)
            busy = true
            scope.launch {
                val imported = mutableListOf<String>()
                var failed = 0
                try {
                    for (uri in uris.take(available)) {
                        try { imported += withContext(Dispatchers.IO) { store.importPhoto(uri) } }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { failed++ }
                    }
                    if (imported.isNotEmpty()) store.attachPhotos(r.id, imported)
                    if (failed > 0 || uris.size > available) message("Added ${imported.size}; ${failed + (uris.size - available).coerceAtLeast(0)} photo(s) not added.")
                } catch (e: CancellationException) {
                    imported.forEach { store.photoFile(it)?.delete() }
                    throw e
                } catch (e: Exception) {
                    imported.forEach { store.photoFile(it)?.delete() }
                    message("Could not attach photos: ${e.message}")
                } finally { busy = false }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = back) { Text("Back") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = edit) { Text("Edit") }
                TextButton(onClick = delete) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
            Text(r.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(if (r.pending) "Pending order" else if (r.kind == MaintenanceKind.ORDER) "Archived • completed" else "Service log",
                color = if (r.pending) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            Text("Created ${localDate(r.created)}", style = MaterialTheme.typography.bodySmall)
            r.serviceDate?.let { Text((if (r.pending) "Planned date: " else "Service date: ") + it) }
            r.odometerKm?.let { Text("Odometer: $it km") }
            if (r.notes.isNotBlank()) Text(r.notes)
            if (r.pending) Button(onClick = { finish = true }, modifier = Modifier.fillMaxWidth()) { Text("Mark done & archive") }
        }
        r.source?.let { source -> item { SourceCard(source) } }
        item { Text("Parts & costs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
        if (r.parts.isEmpty()) item { Text("No parts listed. Tap Edit to add parts.") }
        items(r.parts, key = { it.id }) { p ->
            Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(p.name, fontWeight = FontWeight.SemiBold)
                    Text("${p.quantity} × " + (p.unitCents?.let { MaintenanceMoney.format(it, r.currency) } ?: "Unpriced"))
                    p.totalCents?.let { Text("Line total: ${MaintenanceMoney.format(it, r.currency)}") }
                    if (p.link.isNotBlank() && validPartsLink(p.link)) {
                        Text(p.link, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.link))) }.onFailure { message("No browser available") }
                        }) { Text("Open part link") }
                    }
                }
            }
        }
        item { CostSummary(r.partsCents, r.laborCents, r.otherCents, r.currency, r.unpricedParts) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Photos (${r.photos.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(enabled = !busy && r.photos.size < 100, onClick = { picker.launch(arrayOf("image/*")) }) { Text("+ Add photos") }
            }
        }
        items(r.photos, key = { it }) { photo ->
            Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(8.dp)) {
                    PhotoImage(store, photo, false, Modifier.fillMaxWidth().height(175.dp).clickable { preview = photo })
                    Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { preview = photo }) { Text("View") }
                        TextButton(onClick = { remove = photo }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
    if (busy) AlertDialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text("Adding photos…") }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
    if (finish) CompleteDialog(r, { finish = false }) { date, km -> finish = false; complete(date, km) }
    preview?.let { name ->
        AlertDialog(onDismissRequest = { preview = null }, text = { PhotoImage(store, name, true, Modifier.fillMaxWidth().heightIn(max = 480.dp)) },
            confirmButton = { TextButton(onClick = { preview = null }) { Text("Close") } })
    }
    remove?.let { name ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Remove photo?") },
            confirmButton = { TextButton(onClick = {
                runCatching { store.removePhoto(r.id, name) }.onFailure { message("Could not remove photo: ${it.message}") }; remove = null
            }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancel") } })
    }
}

@Composable
private fun CompleteDialog(r: MaintenanceRecord, dismiss: () -> Unit, done: (LocalDate, Long) -> Unit) {
    var date by remember { mutableStateOf(LocalDate.now().toString()) }
    var km by remember { mutableStateOf(r.odometerKm?.toString().orEmpty()) }
    val d = parseDate(date)
    val k = parseKm(km)
    AlertDialog(onDismissRequest = dismiss, title = { Text("Complete and archive order") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Record the completion date and actual vehicle odometer. Parts, costs and photos will be retained.")
            DateField(date, { date = it }, "Completion date", d == null)
            OutlinedTextField(km, { km = it.filter(Char::isDigit).take(7) }, label = { Text("Odometer (km)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, isError = km.isNotEmpty() && k == null)
        }
    }, confirmButton = { Button(onClick = { if (d != null && k != null) done(d, k) }, enabled = d != null && k != null) { Text("Archive") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}

private fun parseDate(value: String) = runCatching { LocalDate.parse(value.trim()) }.getOrNull()
private fun parseKm(value: String) = value.toLongOrNull()?.takeIf { it in 0L..9_999_999L }
@Composable
private fun DateField(value: String, change: (String) -> Unit, label: String, invalid: Boolean) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value, { change(it.take(10)) }, modifier = Modifier.weight(1f), label = { Text(label) },
            placeholder = { Text("YYYY-MM-DD") }, isError = invalid, singleLine = true)
        TextButton(onClick = {
            val d = parseDate(value) ?: LocalDate.now()
            DatePickerDialog(context, { _, year, month, day -> change(LocalDate.of(year, month + 1, day).toString()) },
                d.year, d.monthValue - 1, d.dayOfMonth).show()
        }) { Text("Pick") }
    }
}

@Composable
private fun SourceCard(source: MaintenanceSource) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Source: ${source.kind} • ${source.reference}", fontWeight = FontWeight.SemiBold)
            Text(source.detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}
@Composable
private fun CostSummary(parts: Long, labor: Long, other: Long, currency: String, unknown: Int) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Parts: ${MaintenanceMoney.format(parts, currency)}")
            Text("Labour: ${MaintenanceMoney.format(labor, currency)}")
            Text("Other: ${MaintenanceMoney.format(other, currency)}")
            HorizontalDivider()
            Text((if (unknown > 0) "Known total: " else "Repair total: ") + MaintenanceMoney.format(parts + labor + other, currency),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            if (unknown > 0) Text("$unknown unpriced part(s) not included in total.", color = MaterialTheme.colorScheme.secondary)
        }
    }
}
@Composable
private fun PhotoImage(store: MaintenanceStore, name: String, large: Boolean, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, name, large) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val file = store.photoFile(name) ?: return@runCatching null
                if (!file.isFile) return@runCatching null
                BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = if (large) 1 else 4 })?.asImageBitmap()
            }.getOrNull()
        }
    }
    val bitmap = image
    if (bitmap != null) Image(bitmap, "Maintenance photo", modifier, contentScale = ContentScale.Fit)
    else Box(modifier.heightIn(min = 56.dp), contentAlignment = Alignment.Center) { Text("Photo loading / unavailable") }
}
