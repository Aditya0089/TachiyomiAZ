package eu.kanade.tachiyomi.ui.source.browse

import android.util.TypedValue
import android.view.View
import com.bumptech.glide.load.engine.DiskCacheStrategy
import eu.davidea.flexibleadapter.FlexibleAdapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.glide.GlideApp
import eu.kanade.tachiyomi.data.glide.toMangaThumbnail
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.databinding.SourceCompactGridItemBinding
import eu.kanade.tachiyomi.widget.StateImageViewTarget
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Class used to hold the displayed data of a manga in the catalogue, like the cover or the title.
 * All the elements from the layout file "item_source_grid" are available in this class.
 *
 * @param view the inflated view for this holder.
 * @param adapter the adapter handling this holder.
 * @constructor creates a new catalogue holder.
 */
open class SourceGridHolder(private val view: View, private val adapter: FlexibleAdapter<*>) :
    SourceHolder<SourceCompactGridItemBinding>(view, adapter) {
    override val binding = SourceCompactGridItemBinding.bind(view)
    private val preferences: PreferencesHelper = Injekt.get()
    private var cachedRadiusDp: Int = -1

    init {
        binding.card.clipToOutline = true
        applyCornerRadius()
    }

    private fun applyCornerRadius() {
        val radiusDp = preferences.eh_library_corner_radius().get()
        if (radiusDp != cachedRadiusDp) {
            cachedRadiusDp = radiusDp
            binding.card.radius = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                radiusDp.toFloat(),
                view.context.resources.displayMetrics
            )
        }
    }

    /**
     * Method called from [CatalogueAdapter.onBindViewHolder]. It updates the data for this
     * holder with the given manga.
     *
     * @param manga the manga to bind.
     */
    override fun onSetValues(manga: Manga) {
        // Set manga title
        binding.title.text = manga.title

        // Set alpha of thumbnail.
        binding.thumbnail.alpha = if (manga.favorite) 0.3f else 1.0f

        setImage(manga)
    }

    override fun setImage(manga: Manga) {
        applyCornerRadius()

        if (!manga.thumbnail_url.isNullOrEmpty()) {
            GlideApp.with(view.context)
                .load(manga.toMangaThumbnail())
                .diskCacheStrategy(DiskCacheStrategy.DATA)
                .centerCrop()
                .dontAnimate()
                .placeholder(android.R.color.transparent)
                .into(StateImageViewTarget(binding.thumbnail, binding.progress))
        } else {
            GlideApp.with(view.context).clear(binding.thumbnail)
        }
    }
    }
