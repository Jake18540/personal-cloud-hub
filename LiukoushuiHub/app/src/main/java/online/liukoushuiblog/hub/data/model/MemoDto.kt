package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.Serializable

@Serializable
data class MemosResponse(
    val memos: List<MemoDto> = emptyList(),
    val nextPageToken: String? = null
)

@Serializable
data class MemoDto(
    val name: String, // e.g. "memos/B7Tn9XxTdMZWxuseTccgN3"
    val state: String? = "NORMAL",
    val creator: String? = null, // e.g. "users/7"
    val creatorName: String? = null, // e.g. "mahaoyang"
    val createTime: String? = null,
    val updateTime: String? = null,
    val content: String = "",
    val visibility: String = "PRIVATE", // "PUBLIC", "PROTECTED", "PRIVATE"
    val tags: List<String> = emptyList(),
    val pinned: Boolean = false,
    val attachments: List<MemoAttachmentDto> = emptyList(),
    val snippet: String? = null
) {
    val id: String get() = name.substringAfterLast("/")
    val displayContent: String get() = stripSyncTag(content)
}

@Serializable
data class MemoAttachmentDto(
    val name: String? = null,
    val filename: String? = null,
    val type: String? = null,
    val size: String? = null,
    val externalLink: String? = null,
    val createTime: String? = null
)

@Serializable
data class CreateMemoRequest(
    val content: String,
    val visibility: String = "PRIVATE",
    val attachments: List<MemoAttachmentDto> = emptyList()
)

@Serializable
data class UpdateMemoRequest(
    val content: String,
    val visibility: String = "PRIVATE"
)

@Serializable
data class CreateAttachmentRequest(
    val filename: String,
    val type: String,
    val content: String // Base64 编码的图片原始二进制数据
)

@Serializable
data class CreateUserRequest(
    val username: String,
    val password: String,
    val role: String = "USER"
)

@Serializable
data class ListUsersResponse(
    val users: List<UserDto> = emptyList(),
    val nextPageToken: String? = null
)

@Serializable
data class UserDto(
    val name: String = "",
    val username: String = "",
    val role: String = "USER",
    val email: String? = null,
    val nickname: String? = null,
    val displayName: String? = null,
    val avatarUrl: String? = null
) {
    val effectiveDisplayName: String
        get() = nickname?.ifBlank { null }
            ?: displayName?.ifBlank { null }
            ?: username.ifBlank { name.substringAfter("users/") }
}

@Serializable
data class PasswordCredentials(
    val username: String,
    val password: String
)

@Serializable
data class SignInRequest(
    val passwordCredentials: PasswordCredentials
)

@Serializable
data class SignInResponse(
    val user: UserDto? = null,
    val accessToken: String = "",
    val accessTokenExpiresAt: String? = null
)

@Serializable
data class CreatePersonalAccessTokenRequest(
    val description: String = "LiuKoushuiHub Mobile Client",
    val expiresInDays: Int = 0
)

@Serializable
data class PersonalAccessTokenDto(
    val name: String = "",
    val description: String = "",
    val createdAt: String? = null,
    val expiresAt: String? = null
)

@Serializable
data class CreatePersonalAccessTokenResponse(
    val personalAccessToken: PersonalAccessTokenDto? = null,
    val token: String = ""
)
