package online.liukoushuiblog.hub.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey
import online.liukoushuiblog.hub.data.model.BlogPost

@Entity(tableName = "blog_posts")
data class BlogPostEntity(
    @PrimaryKey val id: String,
    val title: String,
    val excerpt: String,
    val coverUrl: String?,
    val permalink: String?,
    val publishTime: String?,
    val cachedOrder: Int = 0
)

fun BlogPostEntity.toDomain(): BlogPost = BlogPost(
    id = id,
    title = title,
    excerpt = excerpt,
    coverUrl = coverUrl,
    permalink = permalink,
    publishTime = publishTime
)

fun BlogPost.toEntity(order: Int = 0): BlogPostEntity = BlogPostEntity(
    id = id,
    title = title,
    excerpt = excerpt,
    coverUrl = coverUrl,
    permalink = permalink,
    publishTime = publishTime,
    cachedOrder = order
)
