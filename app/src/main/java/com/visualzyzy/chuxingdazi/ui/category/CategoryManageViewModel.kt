package com.visualzyzy.chuxingdazi.ui.category

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.visualzyzy.chuxingdazi.data.db.entity.CategoryEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.model.FieldDef
import com.visualzyzy.chuxingdazi.data.model.FieldSchemaCodec
import com.visualzyzy.chuxingdazi.data.repo.CategoryFieldImpactSnapshot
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
    val deletionImpact: CategoryFieldImpactSnapshot? = null,
    val colorSaved: Boolean = false,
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
    private val _feedback = MutableStateFlow<String?>(null)
    internal val feedback = _feedback.asStateFlow()

    fun openEditor(category: CategoryEntity) = showEditor(CategoryEditorState(baseline = category))

    fun startCreating() = showEditor(CategoryEditorState())

    fun closeEditor() = showEditor(null)

    private fun showEditor(state: CategoryEditorState?) {
        if (_editor.value?.saving != true) _editor.value = state
    }

    internal fun editDraft(change: (CategoryEditorState) -> CategoryEditorState) {
        val current = _editor.value ?: return
        if (current.saving) return
        _editor.value = change(current).copy(issue = current.issue as? CategoryEditorIssue.Conflict, deletionImpact = null)
    }

    fun updateDraftColor(hex: String) = editDraft { it.copy(color = hex) }

    internal suspend fun acceptColorResult(hex: String) {
        val draft = _editor.value ?: return
        val baseline = draft.baseline
        if (baseline == null) {
            updateDraftColor(hex)
            return
        }
        val latest = try {
            categoryRepository.getById(baseline.id)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (_editor.value == draft) {
                _editor.value = draft.copy(issue = CategoryEditorIssue.Message("颜色已保存，无法读取最新分类，请重新打开核对"))
            }
            return
        }
        if (_editor.value != draft) return
        _feedback.value = "「${baseline.name}」的颜色已保存为 $hex"
        val sameCategoryExceptColor = latest != null && latest.color == hex &&
            latest.copy(color = baseline.color, updatedAt = baseline.updatedAt) == baseline
        _editor.value = if (sameCategoryExceptColor) {
            draft.copy(baseline = latest, color = hex, colorSaved = true, deletionImpact = null)
        } else {
            draft.copy(issue = CategoryEditorIssue.Conflict(latest))
        }
    }

    fun loadLatestCategory() {
        val conflict = _editor.value?.issue as? CategoryEditorIssue.Conflict ?: return
        val latest = conflict.latest ?: return
        openEditor(latest)
    }

    suspend fun isNameTaken(name: String, excludeId: String?): Boolean =
        categoryRepository.isNameTaken(name, excludeId)

    fun saveEditor() {
        val draft = _editor.value ?: return
        if (draft.saving || draft.deletionImpact != null || draft.name.isBlank() || draft.issue is CategoryEditorIssue.Conflict) return
        val baseline = draft.baseline
        val originalKeys = baseline?.let { FieldSchemaCodec.decode(it.fieldSchema).mapTo(HashSet()) { field -> field.key } }.orEmpty()
        val draftKeys = draft.fields.mapTo(HashSet()) { it.key }
        val removed = originalKeys - draftKeys
        if (baseline == null || removed.isEmpty()) {
            persist(draft)
            return
        }
        _editor.value = draft.copy(saving = true, issue = null)
        viewModelScope.launch {
            try {
                val impact = categoryRepository.fieldValuesImpactSnapshot(baseline.id, removed, draftKeys - originalKeys)
                _editor.value = draft.copy(deletionImpact = impact, issue = null)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                _editor.value = draft.copy(issue = CategoryEditorIssue.Message("无法核对模板字段影响，请重试"))
            }
        }
    }

    fun cancelFieldDeletionImpact() {
        val draft = _editor.value ?: return
        if (!draft.saving) _editor.value = draft.copy(deletionImpact = null)
    }

    fun confirmFieldDeletionImpact() {
        val draft = _editor.value ?: return
        if (draft.deletionImpact != null && !draft.saving) persist(draft)
    }

    private fun persist(draft: CategoryEditorState) {
        submit(draft, failureMessage = "分类保存失败，请重试", successMessage = "已保存分类「${draft.name.trim()}」") {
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
                    expectedImpact = draft.deletionImpact,
                )
            }
        }
    }

    fun deleteCustom() {
        val draft = _editor.value ?: return
        val category = draft.baseline ?: return
        if (category.isBuiltin || draft.issue is CategoryEditorIssue.Conflict) return
        submit(draft, failureMessage = "分类删除失败，请重试", successMessage = "已删除分类「${category.name}」") {
            categoryRepository.deleteCustom(category.id, expectedUpdatedAt = category.updatedAt)
        }
    }

    private fun submit(draft: CategoryEditorState, failureMessage: String, successMessage: String, write: suspend () -> Unit) {
        if (draft.saving) return
        _editor.value = draft.copy(saving = true, issue = null, deletionImpact = null)
        viewModelScope.launch {
            val issue = try {
                write()
                _feedback.value = successMessage
                null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (conflict: VersionConflictException) {
                try {
                    val latest = draft.baseline?.let { categoryRepository.getById(it.id) }
                    if (draft.deletionImpact != null && latest == draft.baseline) {
                        CategoryEditorIssue.Message("待删字段值已有变化，请重新查看影响后确认")
                    } else {
                        CategoryEditorIssue.Conflict(latest)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    CategoryEditorIssue.Message("分类状态读取失败，请重试")
                }
            } catch (duplicate: NameConflictException) {
                CategoryEditorIssue.Message(duplicate.message ?: "已有同名分类")
            } catch (invalid: CategoryTemplateException) {
                CategoryEditorIssue.Message(invalid.message ?: failureMessage)
            } catch (missing: IllegalArgumentException) {
                CategoryEditorIssue.Conflict(latest = null)
            } catch (error: Exception) {
                CategoryEditorIssue.Message(failureMessage)
            }
            _editor.value = issue?.let { draft.copy(issue = it, deletionImpact = null) }
        }
    }
}
