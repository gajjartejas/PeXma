package com.gajjartejas.expenses.feature.purchase

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import androidx.navigation.NavController
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.DocumentTag
import com.gajjartejas.expenses.core.model.ExpenseFrequency
import com.gajjartejas.expenses.core.model.ExpenseNecessity
import com.gajjartejas.expenses.core.model.ExpensePredictability
import com.gajjartejas.expenses.core.model.ItemCategoryType
import com.gajjartejas.expenses.core.model.MeasurementUnit
import com.gajjartejas.expenses.core.ui.components.ChoiceChips
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.Option
import com.gajjartejas.expenses.core.ui.components.PairedFields
import com.gajjartejas.expenses.core.ui.components.PickerField
import com.gajjartejas.expenses.core.ui.components.SecondaryButton
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.feature.common.Choice
import com.gajjartejas.expenses.feature.common.ChooseField
import com.gajjartejas.expenses.feature.common.IconChoice
import com.gajjartejas.expenses.feature.common.IconField
import kotlinx.coroutines.launch

private val units = listOf(Option<String?>(null, "Unit")) + MeasurementUnit.entries.map { Option<String?>(it.name, it.label) }

/** Name, brand, type, catalog category, classification, measurements and photos of an item. */
@Composable
fun ItemFields(nav: NavController, line: DraftLine, onChange: (DraftLine) -> Unit, nameError: String? = null) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            runCatching { container.files.import(uri) }.onSuccess { onChange(line.copy(photos = line.photos + SavedAttachment.of(it.copy(tag = DocumentTag.PRODUCT)))) }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LedgerTextField(line.name, { onChange(line.copy(name = it)) }, "Item name", error = nameError, capitalization = KeyboardCapitalization.Words)
        IconField(
            nav, line.name.ifBlank { "Item" }, IconChoice(line.icon), { onChange(line.copy(icon = it.name)) }, Icons.Outlined.Inventory2,
            none = "None chosen. The first photo is shown, or the category’s icon.", ownPicture = false,
        )
        LedgerTextField(line.company, { onChange(line.copy(company = it)) }, "Brand or company", capitalization = KeyboardCapitalization.Words)
        Text("Item type", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ChoiceChips(ItemCategoryType.entries, setOf(ItemCategoryType.valueOf(line.itemType)), { it.label }, { onChange(line.copy(itemType = it.name)) })
        ChooseField(
            nav, "Catalog category", Choice.CATEGORY, line.catalogCategoryId, { onChange(line.copy(catalogCategoryId = it)) }, none = "None",
            supporting = "For browsing the catalog, e.g. Electronics. Spending categories are set on the purchase.",
        )
        SectionHeader("Classification")
        ClassificationPickers(
            frequency = ExpenseFrequency.valueOf(line.frequency),
            predictability = ExpensePredictability.valueOf(line.predictability),
            necessity = ExpenseNecessity.valueOf(line.necessity),
            onFrequency = { onChange(line.copy(frequency = it.name)) },
            onPredictability = { onChange(line.copy(predictability = it.name)) },
            onNecessity = { n -> if (n != null) onChange(line.copy(necessity = n.name)) },
        )
        SectionHeader("Measurements")
        PairedFields {
            LedgerTextField(line.weightText, { onChange(line.copy(weightText = it.filter { c -> c.isDigit() || c == '.' })) }, "Weight", Modifier.weight(1f), keyboardType = KeyboardType.Decimal)
            PickerField("Weight unit", units, line.weightUnit, { onChange(line.copy(weightUnit = it)) }, Modifier.weight(1f))
        }
        PairedFields {
            LedgerTextField(line.sizeText, { onChange(line.copy(sizeText = it.filter { c -> c.isDigit() || c == '.' })) }, "Size", Modifier.weight(1f), keyboardType = KeyboardType.Decimal)
            PickerField("Size unit", units, line.sizeUnit, { onChange(line.copy(sizeUnit = it)) }, Modifier.weight(1f))
        }
        LedgerTextField(line.description, { onChange(line.copy(description = it)) }, "Notes about the item", singleLine = false, minLines = 2)
        SectionHeader("Photos")
        PhotoStrip(line.photos, onRemove = { id -> onChange(line.copy(photos = line.photos.filterNot { it.id == id })) })
        SecondaryButton("Add photo", onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, icon = Icons.Outlined.AddAPhoto)
    }
}

@Composable
fun ClassificationPickers(
    frequency: ExpenseFrequency,
    predictability: ExpensePredictability,
    necessity: ExpenseNecessity?,
    onFrequency: (ExpenseFrequency) -> Unit,
    onPredictability: (ExpensePredictability) -> Unit,
    onNecessity: (ExpenseNecessity?) -> Unit,
    allowUnset: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Necessity", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val options: List<ExpenseNecessity?> = (if (allowUnset) listOf<ExpenseNecessity?>(null) else emptyList()) + ExpenseNecessity.entries
        ChoiceChips(options, setOf(necessity), { it?.label ?: "Not set" }, onNecessity)
        if (!allowUnset || necessity != null) {
            PairedFields {
                PickerField("Frequency", ExpenseFrequency.entries.map { Option(it, it.label) }, frequency, onFrequency, Modifier.weight(1f))
                PickerField("Predictability", ExpensePredictability.entries.map { Option(it, it.label) }, predictability, onPredictability, Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun PhotoStrip(photos: List<SavedAttachment>, onRemove: ((String) -> Unit)?) {
    val container = LocalAppContainer.current
    if (photos.isEmpty()) {
        Text("No photos yet", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(photos, key = { it.id }) { photo ->
            Row(verticalAlignment = Alignment.Top) {
                AsyncImage(
                    model = container.files.file(photo.thumbnailPath ?: photo.localPath),
                    contentDescription = photo.fileName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(88.dp).clip(RoundedCornerShape(10.dp)),
                )
                if (onRemove != null) {
                    IconButton(onClick = { onRemove(photo.id) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.Close, contentDescription = "Remove ${photo.fileName}")
                    }
                }
            }
        }
    }
}
