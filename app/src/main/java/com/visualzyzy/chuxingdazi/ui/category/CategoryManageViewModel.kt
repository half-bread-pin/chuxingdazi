package com.visualzyzy.chuxingdazi.ui.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import com.visualzyzy.chuxingdazi.data.repo.CategoryTemplateException
import com.visualzyzy.chuxingdazi.data.repo.NameConflictException
import com.visualzyzy.chuxingdazi.data.repo.PlaceRepository
import com.visualzyzy.chuxingdazi.data.repo.VersionConflictException
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal data class CategoryEditorState(
    val baseline: CategoryEntity? = null,
    val name: String = baseline?.name.orEmpty(),
    val iconKey: String = baseline?.iconKey ?: "other_point",
    val color: String = baseline?.color ?: "#94A3B8",
    val fields: List<FieldDef> = FieldSchemaCodec.decode(baseline?.fieldSchema ?: "[]"),
    val saving: Boolean = false,
    val issue: CategoryEditorIssue? = null,
)

internal sealed interface CategoryEditorIssue {
    data class Message(val text: String) : CategoryEditorIssue
    data class Conflict(val latest: CategoryEntity?) : CategoryEditorIssue
}

@HiltViewModel
class CategoryManageViewModel @Inject constructor(
    private val categoryRepository: CategoryRepository,
    private val placeRepository: PlaceRepository,
) : ViewModel() {

    val categories: StateFlow<List<CategoryEntity>> =
        categoryRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val places: StateFlow<List<PlaceEntity>> =
        placeRepository.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _editor = MutableStateFlow<CategoryEditorState?>(null)
    internal val editor = _editor.asStateFlow()

    fun openEditor(category: CategoryEntity) = showEditor(CategoryEditorState(baseline = category))

    fun startCreating() = showEditor(CategoryEditorState())

    fun closeEditor() = showEditor(null)

    private fun showEditor(state: CategoryEditorState?) {
        if (_editor.value?.saving != true) _editor.value = state
    }

    internal fun editDraft(change: (CategoryEditorState) -> CategoryEditorState) {
        val current = _editor.value ?: return
        if (current.saving) return
        _editor.value = change(current).copy(issue = current.issue as? CategoryEditorIssue.Conflict)
    }

    fun updateDraftColor(hex: String) = editDraft { it.copy(color = hex) }

    fun loadLatestCategory() {
        val conflict = _editor.value?.issue as? CategoryEditorIssue.Conflict ?: return
        val latest = conflict.latest ?: return
        openEditor(latest)
    }

    suspend fun isNameTaken(name: String, excludeId: String?): Boolean =
        categoryRepository.isNameTaken(name, excludeId)

    fun saveEditor() {
        val draft = _editor.value ?: return
        if (draft.name.isBlank() || draft.issue is CategoryEditorIssue.Conflict) return
        submit(draft, failureMessage = "分类保存失败，请重试") {
            val baseline = draft.baseline
            val name = draft.name.trim()
            if (baseline == null) {
                categoryRepository.create(name, draft.iconKey, draft.color, draft.fields)
            } else {
                categoryRepository.updateCategoryVersioned(
                    categoryId = baseline.id,
                    expectedUpdatedAt = baseline.updatedAt,
                    name = name.takeIf { it != baseline.name },
                    iconKey = draft.iconKey.takeIf { it != baseline.iconKey },
                    color = draft.color.takeIf { it != baseline.color },
                    schema = draft.fields.takeIf { it != FieldSchemaCodec.decode(baseline.fieldSchema) },
                )
            }
        }
    }

    fun deleteCustom() {
        val draft = _editor.value ?: return
        val category = draft.baseline ?: return
        if (category.isBuiltin || draft.issue is CategoryEditorIssue.Conflict) return
        submit(draft, failureMessage = "分类删除失败，请重试") {
            categoryRepository.deleteCustom(category.id, expectedUpdatedAt = category.updatedAt)
        }
    }

    private fun submit(draft: CategoryEditorState, failureMessage: String, write: suspend () -> Unit) {
        if (draft.saving) return
        _editor.value = draft.copy(saving = true, issue = null)
        viewModelScope.launch {
            val issue = try {
                write()
                null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (conflict: VersionConflictException) {
                val latest = draft.baseline?.let { categoryRepository.getById(it.id) }
                CategoryEditorIssue.Conflict(latest)
            } catch (duplicate: NameConflictException) {
                CategoryEditorIssue.Message(duplicate.message ?: "已有同名分类")
            } catch (invalid: CategoryTemplateException) {
                CategoryEditorIssue.Message(invalid.message ?: failureMessage)
            } catch (missing: IllegalArgumentException) {
                CategoryEditorIssue.Conflict(latest = null)
            } catch (error: Exception) {
                CategoryEditorIssue.Message(failureMessage)
            }
            _editor.value = issue?.let { draft.copy(issue = it) }
        }
    }
}
