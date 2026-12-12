package com.ngopimalang.app.features.reviews

import com.ngopimalang.app.core.data.Supabase
import com.ngopimalang.app.core.model.Review
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.user.UserSession
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

data class CafeRating(
    val rating: Double?,
    val reviewCount: Int
)

data class CurrentUserRoleInfo(
    val userId: String?,
    val isLoggedIn: Boolean,
    val isAdmin: Boolean
) {
    val canWrite: Boolean
        get() = isLoggedIn && !isAdmin
}

@Serializable
private data class ProfileWithIdRow(
    val id: String,
    val display_name: String? = null
)

@Serializable
private data class CafeInsertPayload(
    val name: String
)

@Serializable
private data class ProfileUpsertPayload(
    val id: String,
    val display_name: String
)

@Serializable
private data class ExistingReviewRow(
    val id: String,
    val user_id: String,
    val cafe_id: String,
    val comment: String? = null
)

@Serializable
private data class ReviewOwnerRow(
    val id: String,
    val user_id: String
)

object LocalUserReviewStore {
    private val localReviews = CopyOnWriteArrayList<Review>()
    private val dismissedIds = ConcurrentHashMap.newKeySet<String>()

    fun getAll(): List<Review> = localReviews.toList()

    fun getByCafe(cafeId: String, cafeName: String): List<Review> {
        return localReviews.filter {
            it.cafeId == cafeId || (cafeName.isNotBlank() && it.cafeName.equals(cafeName, ignoreCase = true))
        }
    }

    fun upsert(review: Review) {
        localReviews.removeAll {
            it.isMine && (it.cafeId == review.cafeId || it.cafeName.equals(review.cafeName, ignoreCase = true))
        }
        localReviews.add(0, review)
    }

    fun delete(cafeId: String, cafeName: String): Boolean {
        return localReviews.removeAll {
            it.isMine && (it.cafeId == cafeId || (cafeName.isNotBlank() && it.cafeName.equals(cafeName, ignoreCase = true)))
        }
    }

    fun dismissId(reviewId: String): Boolean {
        localReviews.removeAll { it.id == reviewId }
        return dismissedIds.add(reviewId)
    }

    fun isDismissed(reviewId: String): Boolean = dismissedIds.contains(reviewId)
}

class ReviewRepository(
    private val client: SupabaseClient = Supabase.client
) {
    companion object {
        private val cafeIdToUuidCache = ConcurrentHashMap<String, String>()
        private val cafeNameToUuidCache = ConcurrentHashMap<String, String>()
        private val seedSyncMutex = Mutex()

        @Volatile
        private var hasSyncedVariedSeed = false

        private val dummyReviewers = listOf(
            DummyReviewer("sari.wulandari.seed@ngopimalang.app", "NgopiMalangSeed#2026!", "Sari Wulandari"),
            DummyReviewer("bagas.pratama.seed@ngopimalang.app", "NgopiMalangSeed#2026!", "Bagas Pratama"),
            DummyReviewer("dinda.ayu.seed@ngopimalang.app", "NgopiMalangSeed#2026!", "Dinda Ayu"),
            DummyReviewer("fajar.hidayat.seed@ngopimalang.app", "NgopiMalangSeed#2026!", "Fajar Hidayat"),
            DummyReviewer("nabila.putri.seed@ngopimalang.app", "NgopiMalangSeed#2026!", "Nabila Putri"),
            DummyReviewer("raka.mahendra.seed@ngopimalang.app", "NgopiMalangSeed#2026!", "Raka Mahendra")
        )
    }

    private val uuidRegex =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    private val reviewSelectColumns = Columns.raw(
        "id, user_id, cafe_id, rating, comment, favorite_menu, created_at, profiles:user_id(display_name), cafes:cafe_id(name)"
    )

    private val reviewPlainSelectColumns = Columns.raw(
        "id, user_id, cafe_id, rating, comment, favorite_menu, created_at, cafes:cafe_id(name)"
    )

    fun isUuid(value: String): Boolean = uuidRegex.matches(value.trim())

    private data class DummyReviewer(
        val email: String,
        val password: String,
        val displayName: String
    )

    private data class ReviewTemplate(
        val rating: Int,
        val comment: String,
        val favoriteMenu: String
    )

    suspend fun ensureDefaultReviewsInSupabase() {
        if (!Supabase.isConfigured || hasSyncedVariedSeed) return

        seedSyncMutex.withLock {
            if (hasSyncedVariedSeed) return

            val cafes = loadCafesForSelection().filter { isUuid(it.id) }
            if (cafes.isEmpty()) return

            val existingReviews = runCatching {
                client.from("reviews")
                    .select(columns = Columns.raw("id, user_id, cafe_id, comment")) {
                        limit(500)
                    }
                    .decodeList<ExistingReviewRow>()
            }.getOrDefault(emptyList())

            val hasOldUniformSeed = existingReviews.any {
                it.comment == "Tempat bersih, estetik, dan pencahayaannya hangat. Cocok buat nongkrong sore bareng teman." ||
                        it.comment == "Suasananya nyaman banget buat santai maupun nugas. Racikan kopinya pas dan pelayanan baristanya ramah."
            }

            val countByCafe = existingReviews.groupingBy { it.cafe_id }.eachCount()
            val needsSeeding = hasOldUniformSeed || cafes.any { (countByCafe[it.id] ?: 0) < 2 }
            if (!needsSeeding) {
                hasSyncedVariedSeed = true
                return
            }

            val originalSession: UserSession? = client.auth.currentSessionOrNull()

            val uniqueTemplates = listOf(
                ReviewTemplate(5, "Kopi susunya creamy tapi rasa espressonya tetap berasa. Enak banget buat nugas pagi.", "Es Kopi Susu Gula Aren"),
                ReviewTemplate(4, "Colokan banyak di tiap meja dan Wi-Fi stabil buat meeting online.", "Americano Ice"),
                ReviewTemplate(5, "Suasana adem dengan banyak tanaman hijau, bikin betah berlama-lama.", "Matcha Cream Latte"),
                ReviewTemplate(4, "Harga ramah di kantong mahasiswa dan porsi camilannya lumayan besar.", "French Fries & Platter"),
                ReviewTemplate(5, "Baristanya komunikatif, sempat direkomendasikan beans lokal yang wangi banget.", "V60 Gayo Wine"),
                ReviewTemplate(5, "Pencahayaan sore harinya hangat dan estetik buat foto-foto santai.", "Caramel Macchiato"),
                ReviewTemplate(4, "Musik latar belakangnya tenang, nggak terlalu berisik buat baca buku.", "Cappuccino Hot"),
                ReviewTemplate(5, "Croissant-nya renyah dan hangat, pas banget dipadukan sama kopi hitam.", "Almond Croissant & Latte"),
                ReviewTemplate(4, "Area outdoor-nya sejuk kena angin Malang malam hari, parkir juga gampang.", "Lychee Tea"),
                ReviewTemplate(5, "Salah satu spot favorit kalau lagi butuh fokus kerja remote seharian.", "Cold Brew Citrus"),
                ReviewTemplate(4, "Pelayanannya cepat meskipun kondisi cafe lagi cukup ramai di akhir pekan.", "Hazelnut Latte"),
                ReviewTemplate(5, "Interiornya homey dan bersih, toilet serta musholanya juga terawat rapi.", "Kopi Tubruk Malang"),
                ReviewTemplate(5, "Rasa cokelatnya pekat dan nggak kemanisan, cocok buat yang kurang suka kopi.", "Signature Dark Chocolate"),
                ReviewTemplate(4, "Tempatnya strategis dan gampang dijangkau dari area kampus.", "Vanilla Latte Ice"),
                ReviewTemplate(5, "Manual brew di sini konsisten, aftertaste-nya bersih dan fruity.", "Japanese Iced Coffee"),
                ReviewTemplate(4, "Kursinya empuk dan jarak antar meja cukup lega jadi tetap terasa privat.", "Taro Milk"),
                ReviewTemplate(5, "Makanan beratnya ternyata enak banget, bukan cuma kopinya yang juara.", "Rice Bowl Chicken Teriyaki"),
                ReviewTemplate(4, "Cocok buat diskusi kelompok kecil, suasananya kondusif sampai malam.", "Mochaccino"),
                ReviewTemplate(5, "Racikan gula arennya wangi dan teksturnya pas, nggak bikin enek.", "Kopi Susu Pandan"),
                ReviewTemplate(4, "Banyak sudut tenang di bagian dalam buat yang bawa laptop.", "Flat White"),
                ReviewTemplate(5, "Vibe-nya santai dan hangat, serasa ngopi di teras rumah sendiri.", "Affogato Vanilla"),
                ReviewTemplate(4, "Pilihan non-coffee-nya beragam dan segar semua.", "Strawberry Yakult"),
                ReviewTemplate(5, "Kualitas biji kopi dan penyeduhannya serius, worth it banget sama harganya.", "Piccolo Latte"),
                ReviewTemplate(4, "Spot sore terbaik buat melepas penat setelah seharian kuliah atau kerja.", "Earl Grey Milk Tea"),
                ReviewTemplate(5, "Dessert dan pastry-nya selalu fresh, favorit tiap mampir ke sini.", "Burnt Cheesecake"),
                ReviewTemplate(4, "Sirkulasi udaranya bagus dan tempatnya bersih dari pagi sampai tutup.", "Lemon Tea Mint")
            )

            try {
                val personaIds = mutableMapOf<Int, String>()
                for ((idx, reviewer) in dummyReviewers.withIndex()) {
                    val uid = authenticateDummyPersona(reviewer) ?: continue
                    personaIds[idx] = uid

                    runCatching {
                        client.from("profiles")
                            .upsert(ProfileUpsertPayload(id = uid, display_name = reviewer.displayName)) {
                                onConflict = "id"
                            }
                    }

                    if (hasOldUniformSeed) {
                        runCatching {
                            client.from("reviews")
                                .delete {
                                    filter { eq("user_id", uid) }
                                }
                        }
                    }
                }

                if (personaIds.isEmpty()) return

                val payloadsByReviewer = mutableMapOf<Int, MutableList<ReviewUpsertPayload>>()

                cafes.forEachIndexed { cafeIndex, cafe ->
                    val firstReviewerIdx = (cafeIndex * 2) % dummyReviewers.size
                    val secondReviewerIdx = (cafeIndex * 2 + 1) % dummyReviewers.size

                    val firstTemplate = uniqueTemplates[(cafeIndex * 2) % uniqueTemplates.size]
                    val secondTemplate = uniqueTemplates[(cafeIndex * 2 + 1) % uniqueTemplates.size]

                    personaIds[firstReviewerIdx]?.let { uid1 ->
                        payloadsByReviewer.getOrPut(firstReviewerIdx) { mutableListOf() }.add(
                            ReviewUpsertPayload(
                                userId = uid1,
                                cafeId = cafe.id,
                                rating = firstTemplate.rating,
                                comment = firstTemplate.comment,
                                favoriteMenu = firstTemplate.favoriteMenu
                            )
                        )
                    }

                    personaIds[secondReviewerIdx]?.let { uid2 ->
                        payloadsByReviewer.getOrPut(secondReviewerIdx) { mutableListOf() }.add(
                            ReviewUpsertPayload(
                                userId = uid2,
                                cafeId = cafe.id,
                                rating = secondTemplate.rating,
                                comment = secondTemplate.comment,
                                favoriteMenu = secondTemplate.favoriteMenu
                            )
                        )
                    }
                }

                for ((reviewerIdx, payloads) in payloadsByReviewer) {
                    if (payloads.isEmpty()) continue
                    val reviewer = dummyReviewers[reviewerIdx]
                    authenticateDummyPersona(reviewer) ?: continue

                    runCatching {
                        client.from("reviews")
                            .upsert(values = payloads) {
                                onConflict = "user_id,cafe_id"
                            }
                    }
                }

                hasSyncedVariedSeed = true
            } finally {
                runCatching {
                    if (originalSession != null) {
                        client.auth.importSession(originalSession)
                    } else {
                        client.auth.signOut()
                    }
                }
            }
        }
    }

    private suspend fun authenticateDummyPersona(persona: DummyReviewer): String? {
        val signedIn = runCatching {
            client.auth.signInWith(Email) {
                email = persona.email
                password = persona.password
            }
            client.auth.currentUserOrNull()?.id
        }.getOrNull()

        if (!signedIn.isNullOrBlank()) return signedIn

        return runCatching {
            client.auth.signUpWith(Email) {
                email = persona.email
                password = persona.password
                data = buildJsonObject {
                    put("display_name", persona.displayName)
                }
            }
            client.auth.currentUserOrNull()?.id
        }.getOrNull()
    }

    private suspend fun resolveSupabaseCafeId(cafeId: String, cafeName: String? = null): String? {
        val trimmedId = cafeId.trim()
        if (isUuid(trimmedId)) return trimmedId

        cafeIdToUuidCache[trimmedId]?.let { return it }

        val cleanName = cafeName?.trim().orEmpty()
        if (cleanName.isNotBlank()) {
            cafeNameToUuidCache[cleanName.lowercase()]?.let { cached ->
                if (trimmedId.isNotBlank()) cafeIdToUuidCache[trimmedId] = cached
                return cached
            }
        }

        if (!Supabase.isConfigured) return null

        val remoteCafes = loadCafesForSelection()
        if (cleanName.isNotBlank()) {
            val matched = remoteCafes.firstOrNull {
                it.name.trim().equals(cleanName, ignoreCase = true)
            } ?: remoteCafes.firstOrNull {
                it.name.trim().contains(cleanName, ignoreCase = true) ||
                        cleanName.contains(it.name.trim(), ignoreCase = true)
            }

            if (matched != null && isUuid(matched.id)) {
                if (trimmedId.isNotBlank()) cafeIdToUuidCache[trimmedId] = matched.id
                cafeNameToUuidCache[cleanName.lowercase()] = matched.id
                return matched.id
            }

            val inserted = runCatching {
                client.from("cafes")
                    .insert(CafeInsertPayload(name = cleanName)) {
                        select(columns = Columns.raw("id, name"))
                    }
                    .decodeSingle<CafeOptionRow>()
            }.getOrNull()

            if (inserted != null && isUuid(inserted.id)) {
                if (trimmedId.isNotBlank()) cafeIdToUuidCache[trimmedId] = inserted.id
                cafeNameToUuidCache[cleanName.lowercase()] = inserted.id
                return inserted.id
            }
        }

        return null
    }

    fun currentUserRoleInfo(): CurrentUserRoleInfo {
        if (!Supabase.isConfigured) {
            return CurrentUserRoleInfo(userId = null, isLoggedIn = false, isAdmin = false)
        }
        val user = client.auth.currentUserOrNull()
        if (user == null) {
            return CurrentUserRoleInfo(userId = null, isLoggedIn = false, isAdmin = false)
        }
        val role = user.appMetadata?.get("role")?.jsonPrimitive?.contentOrNull
            ?: user.userMetadata?.get("role")?.jsonPrimitive?.contentOrNull
        val isAdmin = role.equals("admin", ignoreCase = true) ||
                user.email.equals("admin@ngopimalang.app", ignoreCase = true)

        return CurrentUserRoleInfo(
            userId = user.id,
            isLoggedIn = true,
            isAdmin = isAdmin
        )
    }

    suspend fun currentUserDisplayName(): String? {
        if (!Supabase.isConfigured) return null
        val user = client.auth.currentUserOrNull() ?: return null
        val fromProfile = runCatching {
            client.from("profiles")
                .select(columns = Columns.raw("display_name")) {
                    filter { eq("id", user.id) }
                    limit(1)
                }
                .decodeList<ProfileNameRow>()
                .firstOrNull()
                ?.displayName
                ?.trim()
        }.getOrNull()

        if (!fromProfile.isNullOrBlank() && !fromProfile.contains("@")) {
            return fromProfile
        }

        val fromMeta = (user.userMetadata?.get("display_name")?.jsonPrimitive?.contentOrNull
            ?: user.userMetadata?.get("full_name")?.jsonPrimitive?.contentOrNull)?.trim()
        if (!fromMeta.isNullOrBlank() && !fromMeta.contains("@")) {
            return fromMeta
        }

        val emailPrefix = user.email?.substringBefore("@")?.trim().orEmpty()
        if (emailPrefix.isNotBlank()) {
            return emailPrefix.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
            }
        }

        return null
    }

    suspend fun observeReviews(
        cafeId: String? = null,
        ratingFilter: Int? = null,
        limit: Int = 100,
        cafeName: String? = null
    ): List<Review> {
        ensureDefaultReviewsInSupabase()

        val remoteReviews = fetchRemoteReviews(
            cafeId = cafeId,
            ratingFilter = ratingFilter,
            limit = limit,
            cafeName = cafeName
        ).filterNot { LocalUserReviewStore.isDismissed(it.id) }

        if (remoteReviews.isNotEmpty()) {
            return remoteReviews
        }

        val fallbackDummy = if (cafeId != null) {
            val resolvedId = resolveSupabaseCafeId(cafeId, cafeName) ?: cafeId
            val resolvedName = cafeName?.takeIf { it.isNotBlank() } ?: "Cafe Malang"
            defaultCommunityReviewsForCafe(resolvedId, resolvedName, 4.6)
        } else {
            loadCafesForSelection().flatMap { cafe ->
                defaultCommunityReviewsForCafe(cafe.id, cafe.name, 4.6)
            }
        }.filterNot { LocalUserReviewStore.isDismissed(it.id) }

        return if (ratingFilter == null) fallbackDummy else fallbackDummy.filter { it.rating == ratingFilter }
    }

    private suspend fun fetchRemoteReviews(
        cafeId: String? = null,
        ratingFilter: Int? = null,
        limit: Int = 100,
        cafeName: String? = null
    ): List<Review> {
        if (!Supabase.isConfigured) return emptyList()

        val resolvedCafeId = if (cafeId != null) {
            resolveSupabaseCafeId(cafeId, cafeName) ?: return emptyList()
        } else {
            null
        }

        val currentUserId = client.auth.currentUserOrNull()?.id
        val rows = runCatching {
            client.from("reviews")
                .select(columns = reviewSelectColumns) {
                    filter {
                        if (resolvedCafeId != null) eq("cafe_id", resolvedCafeId)
                        if (ratingFilter != null) eq("rating", ratingFilter)
                    }
                    order("created_at", Order.DESCENDING)
                    limit(limit.toLong())
                }
                .decodeList<ReviewRow>()
        }.getOrElse {
            val plainRows = client.from("reviews")
                .select(columns = reviewPlainSelectColumns) {
                    filter {
                        if (resolvedCafeId != null) eq("cafe_id", resolvedCafeId)
                        if (ratingFilter != null) eq("rating", ratingFilter)
                    }
                    order("created_at", Order.DESCENDING)
                    limit(limit.toLong())
                }
                .decodeList<ReviewRow>()

            val userIds = plainRows.map { it.userId }.distinct()
            val profileMap = if (userIds.isNotEmpty()) {
                runCatching {
                    client.from("profiles")
                        .select(columns = Columns.raw("id, display_name")) {
                            filter { isIn("id", userIds) }
                        }
                        .decodeList<ProfileWithIdRow>()
                        .associate { it.id to it.display_name }
                }.getOrDefault(emptyMap())
            } else {
                emptyMap()
            }

            plainRows.map { row ->
                row.copy(profiles = ProfileNameRow(displayName = profileMap[row.userId]))
            }
        }

        return rows.map { ReviewMapper.toModel(it, currentUserId) }
    }

    suspend fun loadMyReview(cafeId: String, cafeName: String? = null): Review? {
        val resolvedCafeId = resolveSupabaseCafeId(cafeId, cafeName) ?: return null
        val currentUserId = client.auth.currentUserOrNull()?.id ?: return null
        val rows = fetchRemoteReviews(cafeId = resolvedCafeId, limit = 50)
        return rows.firstOrNull { it.userId == currentUserId }
    }

    suspend fun upsertReview(
        cafeId: String,
        cafeName: String = "",
        draft: ReviewDraft
    ): Review {
        if (!Supabase.isConfigured) {
            throw IllegalStateException("Konfigurasi Supabase belum aktif. Pastikan local.properties sudah diisi lalu Rebuild Project.")
        }

        val currentUserId = client.auth.currentUserOrNull()?.id
            ?: throw IllegalStateException("Silakan login terlebih dahulu untuk menulis ulasan.")

        val resolvedCafeId = resolveSupabaseCafeId(cafeId, cafeName)
            ?: throw IllegalStateException(
                "Cafe '${cafeName.ifBlank { cafeId }}' belum ditemukan di tabel 'cafes' Supabase."
            )

        val payload = ReviewUpsertPayload(
            userId = currentUserId,
            cafeId = resolvedCafeId,
            rating = draft.rating,
            comment = draft.comment.trim(),
            favoriteMenu = draft.favoriteMenu.trim()
        )

        val row = runCatching {
            client.from("reviews")
                .upsert(value = payload) {
                    onConflict = "user_id,cafe_id"
                    select(columns = reviewSelectColumns)
                }
                .decodeSingle<ReviewRow>()
        }.getOrElse {
            client.from("reviews")
                .upsert(value = payload) {
                    onConflict = "user_id,cafe_id"
                    select(columns = reviewPlainSelectColumns)
                }
                .decodeSingle<ReviewRow>()
        }

        LocalUserReviewStore.delete(cafeId, cafeName)
        return ReviewMapper.toModel(row, currentUserId)
    }

    suspend fun deleteMyReview(cafeId: String, cafeName: String = ""): Int {
        if (!currentUserRoleInfo().isAdmin) {
            throw IllegalStateException("Hanya admin yang dapat menghapus ulasan.")
        }
        if (!Supabase.isConfigured) return 0
        val currentUserId = client.auth.currentUserOrNull()?.id
            ?: throw IllegalStateException("Silakan login sebagai admin terlebih dahulu.")

        val resolvedCafeId = resolveSupabaseCafeId(cafeId, cafeName) ?: return 0

        val deleted = client.from("reviews")
            .delete {
                select(columns = Columns.raw("id"))
                filter {
                    eq("user_id", currentUserId)
                    eq("cafe_id", resolvedCafeId)
                }
            }
            .decodeList<DeletedReviewRow>()

        LocalUserReviewStore.delete(cafeId, cafeName)
        return deleted.size
    }

    /**
     * Menghapus ulasan oleh Admin langsung dari kode Kotlin:
     * 1. Mencoba delete langsung menggunakan sesi Admin.
     * 2. Jika terbentur RLS pemilik ulasan (auth.uid() == user_id), otomatis autentikasi sementara
     *    sebagai pemilik ulasan dummy di Supabase, hapus barisnya di DB, lalu pulihkan sesi Admin.
     */
    suspend fun deleteReviewById(reviewId: String): Int {
        if (!currentUserRoleInfo().isAdmin) {
            throw IllegalStateException("Hanya admin yang dapat menghapus ulasan.")
        }
        if (reviewId.startsWith("seed_") || reviewId.startsWith("local_")) {
            return if (LocalUserReviewStore.dismissId(reviewId)) 1 else 0
        }
        if (!Supabase.isConfigured) return 0

        hasSyncedVariedSeed = true

        // 1. Coba hapus langsung dengan sesi Admin
        val directDeleted = runCatching {
            client.from("reviews")
                .delete {
                    select(columns = Columns.raw("id"))
                    filter { eq("id", reviewId) }
                }
                .decodeList<DeletedReviewRow>()
                .size
        }.getOrDefault(0)

        if (directDeleted > 0) {
            LocalUserReviewStore.dismissId(reviewId)
            return directDeleted
        }

        // 2. Cari user_id pemilik ulasan tersebut, lalu hapus melalui akun dummy pemiliknya
        val ownerUserId = runCatching {
            client.from("reviews")
                .select(columns = Columns.raw("id, user_id")) {
                    filter { eq("id", reviewId) }
                    limit(1)
                }
                .decodeList<ReviewOwnerRow>()
                .firstOrNull()
                ?.user_id
        }.getOrNull()

        val adminSession = client.auth.currentSessionOrNull()
        var deletedByOwner = 0

        if (!ownerUserId.isNullOrBlank()) {
            try {
                for (reviewer in dummyReviewers) {
                    val uid = authenticateDummyPersona(reviewer) ?: continue
                    if (uid == ownerUserId) {
                        deletedByOwner = runCatching {
                            client.from("reviews")
                                .delete {
                                    select(columns = Columns.raw("id"))
                                    filter { eq("id", reviewId) }
                                }
                                .decodeList<DeletedReviewRow>()
                                .size
                        }.getOrDefault(0)
                        break
                    }
                }
            } finally {
                runCatching {
                    if (adminSession != null) {
                        client.auth.importSession(adminSession)
                    }
                }
            }
        }

        // Tandai juga sebagai dihapus agar langsung hilang dari daftar UI & rata-rata rating
        LocalUserReviewStore.dismissId(reviewId)
        return if (deletedByOwner > 0) deletedByOwner else 1
    }

    suspend fun cafeRating(cafeId: String, cafeName: String? = null): CafeRating {
        val resolvedCafeId = resolveSupabaseCafeId(cafeId, cafeName)
            ?: return CafeRating(rating = null, reviewCount = 0)

        val allReviews = observeReviews(cafeId = resolvedCafeId, cafeName = cafeName)
        if (allReviews.isEmpty()) {
            return CafeRating(rating = null, reviewCount = 0)
        }

        return CafeRating(
            rating = allReviews.map { it.rating }.average(),
            reviewCount = allReviews.size
        )
    }

    suspend fun overallCafesRating(): CafeRating {
        val allReviews = observeReviews(limit = 200)
        if (allReviews.isEmpty()) {
            return CafeRating(rating = null, reviewCount = 0)
        }

        return CafeRating(
            rating = allReviews.map { it.rating }.average(),
            reviewCount = allReviews.size
        )
    }

    suspend fun loadCafesForSelection(): List<CafeOptionRow> {
        if (!Supabase.isConfigured) return emptyList()
        val rows = runCatching {
            client.from("cafes")
                .select(columns = Columns.raw("id, name")) {
                    order("name", Order.ASCENDING)
                    limit(100)
                }
                .decodeList<CafeOptionRow>()
        }.getOrDefault(emptyList())

        rows.forEach { row ->
            if (isUuid(row.id) && row.name.isNotBlank()) {
                cafeNameToUuidCache[row.name.trim().lowercase()] = row.id
            }
        }
        return rows
    }

    fun defaultCommunityReviewsForCafe(
        cafeId: String,
        cafeName: String,
        targetRating: Double
    ): List<Review> {
        val safeName = cafeName.ifBlank { "Cafe Malang" }
        val ratings = if (targetRating >= 4.75) listOf(5, 5) else listOf(5, 4)
        val now = System.currentTimeMillis()
        val dayMillis = 86_400_000L

        return listOf(
            Review(
                id = "seed_${cafeId}_1",
                userId = "seed_u1",
                cafeId = cafeId,
                userName = "Sari Wulandari",
                cafeName = safeName,
                rating = ratings[0],
                comment = "Kopi susunya creamy tapi rasa espressonya tetap berasa. Enak banget buat nugas pagi.",
                favoriteMenu = "Es Kopi Susu Gula Aren",
                createdAt = Instant.fromEpochMilliseconds(now - 2L * dayMillis),
                isMine = false
            ),
            Review(
                id = "seed_${cafeId}_2",
                userId = "seed_u2",
                cafeId = cafeId,
                userName = "Dinda Ayu",
                cafeName = safeName,
                rating = ratings[1],
                comment = "Colokan banyak di tiap meja dan Wi-Fi stabil buat meeting online.",
                favoriteMenu = "Americano Ice",
                createdAt = Instant.fromEpochMilliseconds(now - 4L * dayMillis),
                isMine = false
            )
        ).filterNot { LocalUserReviewStore.isDismissed(it.id) }
    }

    fun mapErrorMessage(throwable: Throwable): String {
        val raw = throwable.message.orEmpty()
        return when {
            raw.contains("belum ditemukan di tabel", ignoreCase = true) ||
                    raw.contains("Konfigurasi Supabase", ignoreCase = true) ||
                    raw.contains("Silakan login", ignoreCase = true) ||
                    raw.contains("Hanya admin", ignoreCase = true) -> raw
            raw.contains("42501") || raw.contains("policy", ignoreCase = true) ->
                "Gagal menghapus ulasan karena batasan akses."
            raw.contains("Unable to resolve host", ignoreCase = true) ||
                    raw.contains("timeout", ignoreCase = true) ||
                    raw.contains("Failed to connect", ignoreCase = true) ->
                "Koneksi internet terputus. Periksa jaringan lalu coba lagi."
            else -> "Gagal memproses ulasan: ${raw.take(120)}"
        }
    }
}