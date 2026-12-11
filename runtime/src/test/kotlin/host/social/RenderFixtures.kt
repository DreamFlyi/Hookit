package host.social

import androidx.compose.runtime.Composer
import com.x.urt.items.post.PostModel

object FirstRender {
    @JvmStatic fun render(model: PostModel, composer: Composer, changed: Int) = Unit
}

object SecondRender {
    @JvmStatic fun render(model: PostModel, composer: Composer, changed: Int) = Unit
}
