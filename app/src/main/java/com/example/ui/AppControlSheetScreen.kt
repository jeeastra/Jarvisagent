package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.automation.AppControlCategory
import com.example.automation.AppControlRegistry
import com.example.automation.InstalledControlApp
import com.example.data.JarvisRuntimeConfig
import com.example.ui.theme.JarvisBackground
import com.example.ui.theme.JarvisDanger
import com.example.ui.theme.JarvisOrange
import com.example.ui.theme.JarvisSuccess
import com.example.ui.theme.JarvisSurface
import com.example.ui.theme.JarvisSurfaceElevated
import com.example.ui.theme.JarvisTextMuted
import com.example.ui.theme.JarvisTextPrimary
import com.example.ui.theme.JarvisWarning

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppControlSheetScreen(
    installedApps: List<InstalledControlApp>,
    config: JarvisRuntimeConfig,
    highlightedCategory: AppControlCategory?,
    promptMessage: String?,
    onTogglePackage: (String, AppControlCategory) -> Unit,
    onToggleCategory: (AppControlCategory, Boolean) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onRefreshApps: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onClose() }

    val context = LocalContext.current
    val grouped = remember(installedApps) { installedApps.groupBy { it.category } }
    val orderedCategories = remember(grouped, highlightedCategory) {
        AppControlCategory.entries.filter { (grouped[it]?.isNotEmpty() == true) }.let { nonEmpty ->
            if (highlightedCategory != null && highlightedCategory in nonEmpty) {
                listOf(highlightedCategory) + nonEmpty.filterNot { it == highlightedCategory }
            } else {
                nonEmpty
            }
        }
    }

    var selectedFilter by remember(highlightedCategory) { mutableStateOf<AppControlCategory?>(null) }
    val expandedState = remember(highlightedCategory) {
        mutableStateMapOf<AppControlCategory, Boolean>().apply {
            if (highlightedCategory != null) {
                put(highlightedCategory, true)
            } else {
                AppControlCategory.entries.take(3).forEach { put(it, true) }
            }
        }
    }

    val allowedCount = remember(installedApps, config) {
        installedApps.count {
            AppControlRegistry.isPackageAllowed(it.packageName, it.category, config, context.packageName)
        }
    }

    val visibleCategories = remember(orderedCategories, selectedFilter) {
        if (selectedFilter == null) orderedCategories else orderedCategories.filter { it == selectedFilter }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(JarvisBackground)
    ) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = "APP & CATEGORY CONTROL",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Sirf checked apps & categories ko hi SAIM open/control karega",
                        style = MaterialTheme.typography.labelSmall,
                        color = JarvisTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            navigationIcon = {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(48.dp).testTag("app_control_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = JarvisTextPrimary
                    )
                }
            },
            actions = {
                IconButton(
                    onClick = onRefreshApps,
                    modifier = Modifier.size(48.dp).testTag("app_control_refresh_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh installed apps",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = JarvisSurface)
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!promptMessage.isNullOrBlank()) {
                item {
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = JarvisWarning.copy(alpha = 0.14f)),
                        border = BorderStroke(1.dp, JarvisWarning)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.VerifiedUser,
                                contentDescription = "Permission prompt",
                                tint = JarvisWarning
                            )
                            Text(
                                text = promptMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = JarvisTextPrimary
                            )
                        }
                    }
                }
            }

            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Apps,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "$allowedCount / ${installedApps.size} apps permitted",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = JarvisTextPrimary
                                )
                            }
                            Text(
                                text = "Tap checkboxes only",
                                style = MaterialTheme.typography.labelSmall,
                                color = JarvisSuccess
                            )
                        }
                        Text(
                            text = "Har app ke liye uska tailor-made control playbook ready hai. Kisi app ya uske pure app-type ('Is type ke saare apps') par tick lagayein — kuch type karne ki zaroorat nahi hai.",
                            style = MaterialTheme.typography.bodySmall,
                            color = JarvisTextMuted
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onSelectAll,
                                modifier = Modifier.weight(1f).height(48.dp).testTag("app_control_select_all"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = JarvisBackground
                                )
                            ) {
                                Text("SELECT ALL", style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = onClearAll,
                                modifier = Modifier.weight(1f).height(48.dp).testTag("app_control_clear_all")
                            ) {
                                Text("CLEAR ALL", color = JarvisDanger, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // Category filter chips (zero typing!)
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedFilter == null,
                        onClick = { selectedFilter = null },
                        label = { Text("All (${installedApps.size})") },
                        modifier = Modifier.testTag("filter_chip_all")
                    )
                    orderedCategories.forEach { cat ->
                        val count = grouped[cat]?.size ?: 0
                        FilterChip(
                            selected = selectedFilter == cat,
                            onClick = {
                                selectedFilter = if (selectedFilter == cat) null else cat
                                expandedState[cat] = true
                            },
                            label = { Text("${cat.title.substringBefore(" ")} ($count)") },
                            modifier = Modifier.testTag("filter_chip_${cat.key.lowercase()}")
                        )
                    }
                }
            }

            if (visibleCategories.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Installed apps load ho rahe hain ya koi app list me nahi mila.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = JarvisTextMuted
                            )
                            OutlinedButton(onClick = onRefreshApps, modifier = Modifier.height(48.dp)) {
                                Text("RELOAD APPS")
                            }
                        }
                    }
                }
            } else {
                items(visibleCategories, key = { it.key }) { category ->
                    val appsInCat = grouped[category].orEmpty()
                    val categoryChecked = category.key in config.allowedControlCategories
                    val checkedInCatCount = appsInCat.count {
                        AppControlRegistry.isPackageAllowed(it.packageName, category, config, context.packageName)
                    }
                    val isExpanded = expandedState[category] ?: (selectedFilter == category || highlightedCategory == category)
                    val isHighlighted = category == highlightedCategory

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = JarvisSurface),
                        border = BorderStroke(
                            width = if (isHighlighted) 2.dp else 1.dp,
                            color = if (isHighlighted) JarvisWarning else MaterialTheme.colorScheme.outlineVariant
                        )
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            // Category Checkbox Header ("All <Category> apps — Is type ke saare apps")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(role = Role.Checkbox) {
                                        onToggleCategory(category, !categoryChecked)
                                    }
                                    .testTag("category_row_${category.key.lowercase()}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = categoryChecked,
                                    onCheckedChange = { onToggleCategory(category, it) },
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = JarvisSuccess,
                                        checkmarkColor = JarvisBackground
                                    ),
                                    modifier = Modifier.size(48.dp).testTag("category_checkbox_${category.key.lowercase()}")
                                )
                                Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
                                    Text(
                                        text = "All ${category.title} (${appsInCat.size})",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (categoryChecked) JarvisSuccess else JarvisTextPrimary
                                    )
                                    Text(
                                        text = "Is type ke saare apps allow • $checkedInCatCount/${appsInCat.size} active",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = JarvisTextMuted
                                    )
                                }
                                IconButton(
                                    onClick = { expandedState[category] = !isExpanded },
                                    modifier = Modifier.size(48.dp).testTag("category_expand_${category.key.lowercase()}")
                                ) {
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = if (isExpanded) "Collapse ${category.title}" else "Expand ${category.title}",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            Text(
                                text = category.playbook,
                                style = MaterialTheme.typography.bodySmall,
                                color = JarvisTextMuted,
                                modifier = Modifier.padding(start = 12.dp, end = 8.dp, bottom = 6.dp)
                            )

                            if (isExpanded) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                                appsInCat.forEach { app ->
                                    val appChecked = AppControlRegistry.isPackageAllowed(
                                        packageName = app.packageName,
                                        category = app.category,
                                        cfg = config,
                                        selfPackageName = context.packageName
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .clickable(role = Role.Checkbox) {
                                                onTogglePackage(app.packageName, app.category)
                                            }
                                            .padding(horizontal = 4.dp, vertical = 2.dp)
                                            .testTag("app_row_${app.packageName}"),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = appChecked,
                                            onCheckedChange = { onTogglePackage(app.packageName, app.category) },
                                            colors = CheckboxDefaults.colors(
                                                checkedColor = MaterialTheme.colorScheme.primary,
                                                checkmarkColor = JarvisBackground
                                            ),
                                            modifier = Modifier.size(48.dp).testTag("app_checkbox_${app.packageName}")
                                        )
                                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                            Text(
                                                text = app.label,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = JarvisTextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = app.packageName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = JarvisTextMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (app.hasCustomPlaybook) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = JarvisSurfaceElevated,
                                                border = BorderStroke(1.dp, JarvisOrange.copy(alpha = 0.5f))
                                            ) {
                                                Text(
                                                    text = "Tailored",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
