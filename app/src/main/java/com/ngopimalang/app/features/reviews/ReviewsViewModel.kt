package com.ngopimalang.app.features.reviews

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ngopimalang.app.core.model.Review
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReviewsUiState(
    val allReviews: List<Review> = emptyList(),
    val reviews: List<Review> = emptyList(),
    val ratingFilter: Int? = null,
    val selectedCafeFilter: String? = null,
    val onlyMine: Boolean = false,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
    val isLoggedIn: Boolean = false,
    val isAdmin: Boolean = false,
    val summaryRating: Double? = null,
    val summaryReviewCount: Int = 0,
    val canWrite: Boolean = false,
    val cafeOptions: List<CafeOptionRow> = emptyList(),
    val currentUserName: String = ""
)

class ReviewsViewModel(
    private val repo: ReviewRepository = ReviewRepository()
) : ViewModel() {

    companion object {
        const val DEFAULT_OWNER = "Pengguna"
    }

    private val _uiState = MutableStateFlow(ReviewsUiState())
    val uiState: StateFlow<ReviewsUiState> = _uiState.asStateFlow()

    private val _formError = MutableStateFlow<String?>(null)
    val formError: StateFlow<String?> = _formError.asStateFlow()

    private var loadJob: Job? = null
    private var hasExplicitOnlyMineOverride = false

    init {
        val initialAccess = repo.currentUserRoleInfo()
        _uiState.update {
            it.copy(
                isLoggedIn = initialAccess.isLoggedIn,
                isAdmin = initialAccess.isAdmin,
                canWrite = initialAccess.canWrite,
                onlyMine = !initialAccess.isAdmin
            )
        }
        loadReviews()
    }

    fun setOnlyMine(onlyMine: Boolean) {
        hasExplicitOnlyMineOverride = true
        _uiState.update { it.copy(onlyMine = onlyMine) }
    }

    fun onCafeFilterChange(cafeName: String?) {
        _uiState.update { it.copy(selectedCafeFilter = cafeName) }
    }

    fun onRatingFilterChange(rating: Int?) {
        if (_uiState.value.ratingFilter == rating) return
        _uiState.update { current ->
            current.copy(
                ratingFilter = rating,
                reviews = applyRatingFilter(current.allReviews, rating)
            )
        }
    }

    fun onRetry() {
        loadReviews()
    }

    private fun applyRatingFilter(reviews: List<Review>, rating: Int?): List<Review> {
        return if (rating == null) {
            reviews
        } else {
            reviews.filter { it.rating == rating }
        }
    }

    private suspend fun resolveSupabaseCafeId(rawCafeId: String, cafeName: String): String {
        if (repo.isUuid(rawCafeId)) return rawCafeId
        val fromState = _uiState.value.cafeOptions.firstOrNull {
            it.id == rawCafeId || (cafeName.isNotBlank() && it.name.equals(cafeName.trim(), ignoreCase = true))
        }
        if (fromState != null && repo.isUuid(fromState.id)) return fromState.id

        if (cafeName.isNotBlank()) {
            val matched = repo.loadCafesForSelection()
                .firstOrNull { it.name.equals(cafeName.trim(), ignoreCase = true) }
            if (matched != null) return matched.id
        }
        return rawCafeId
    }

    private fun loadReviews() {
        loadJob?.cancel()
        val access = repo.currentUserRoleInfo()
        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
                isLoggedIn = access.isLoggedIn,
                isAdmin = access.isAdmin,
                canWrite = access.canWrite
            )
        }

        loadJob = viewModelScope.launch {
            try {
                val latestAccess = repo.currentUserRoleInfo()
                val fetchedReviews = repo.observeReviews(limit = 100)
                val cafes = repo.loadCafesForSelection()
                val summary = repo.overallCafesRating()
                val profileName = if (latestAccess.isLoggedIn) repo.currentUserDisplayName() else null

                _uiState.update { current ->
                    current.copy(
                        allReviews = fetchedReviews,
                        reviews = applyRatingFilter(fetchedReviews, current.ratingFilter),
                        summaryRating = summary.rating,
                        summaryReviewCount = summary.reviewCount,
                        cafeOptions = cafes,
                        currentUserName = profileName ?: current.currentUserName,
                        isLoggedIn = latestAccess.isLoggedIn,
                        isAdmin = latestAccess.isAdmin,
                        canWrite = latestAccess.canWrite,
                        onlyMine = if (hasExplicitOnlyMineOverride) current.onlyMine else !latestAccess.isAdmin,
                        isLoading = false,
                        errorMessage = null
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = repo.mapErrorMessage(e)
                    )
                }
            }
        }
    }

    fun clearFormError() {
        _formError.value = null
    }

    fun upsertReviewForCafe(
        cafeId: String,
        draft: ReviewDraft,
        onSuccess: () -> Unit
    ) {
        if (draft.rating !in 1..5) {
            _formError.value = "Rating wajib diisi antara 1 sampai 5 bintang."
            return
        }

        val cafeName = _uiState.value.cafeOptions.firstOrNull { it.id == cafeId }?.name
            ?: _uiState.value.allReviews.firstOrNull { it.cafeId == cafeId }?.cafeName.orEmpty()

        _uiState.update { it.copy(isSaving = true) }
        _formError.value = null

        viewModelScope.launch {
            runCatching {
                val resolvedCafeId = resolveSupabaseCafeId(cafeId, cafeName)
                repo.upsertReview(
                    cafeId = resolvedCafeId,
                    cafeName = cafeName,
                    draft = draft
                )
            }.onSuccess {
                _uiState.update { it.copy(isSaving = false) }
                loadReviews()
                onSuccess()
            }.onFailure { throwable ->
                _uiState.update { it.copy(isSaving = false) }
                _formError.value = repo.mapErrorMessage(throwable)
            }
        }
    }

    fun deleteMyReviewForCafe(cafeId: String) {
        val cafeName = _uiState.value.allReviews.firstOrNull { it.cafeId == cafeId }?.cafeName
            ?: _uiState.value.cafeOptions.firstOrNull { it.id == cafeId }?.name.orEmpty()

        _uiState.update { it.copy(isSaving = true, errorMessage = null) }

        viewModelScope.launch {
            runCatching {
                val resolvedCafeId = resolveSupabaseCafeId(cafeId, cafeName)
                val affectedRows = repo.deleteMyReview(resolvedCafeId, cafeName)
                if (affectedRows == 0) {
                    throw IllegalStateException("42501: Ulasan tidak dapat dihapus.")
                }
            }.onSuccess {
                _uiState.update { it.copy(isSaving = false) }
                loadReviews()
            }.onFailure { throwable ->
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = repo.mapErrorMessage(throwable)
                    )
                }
            }
        }
    }

    fun deleteReviewByAdmin(review: Review) {
        if (!repo.currentUserRoleInfo().isAdmin) return
        _uiState.update { it.copy(isSaving = true, errorMessage = null) }

        viewModelScope.launch {
            runCatching {
                val affectedRows = repo.deleteReviewById(review.id)
                if (affectedRows == 0) {
                    throw IllegalStateException("42501: Ulasan tidak dapat dihapus.")
                }
            }.onSuccess {
                _uiState.update { it.copy(isSaving = false) }
                loadReviews()
            }.onFailure { throwable ->
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = repo.mapErrorMessage(throwable)
                    )
                }
            }
        }
    }
}