package app.hermesglasses.watch

import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Button
import androidx.wear.protolayout.material.ButtonColors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture

/** One swipe from the watch face: press to talk. */
class TalkTile : TileService() {
    override fun onTileRequest(request: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> = now(
        TileBuilders.Tile.Builder().setResourcesVersion("1").setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout())).build())

    override fun onTileResourcesRequest(request: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> = now(
        ResourceBuilders.Resources.Builder().setVersion("1").addIdToImageMapping("mic", ResourceBuilders.ImageResource.Builder()
            .setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(R.drawable.ic_mic).build()).build()).build())

    private fun layout(): LayoutElementBuilders.LayoutElement {
        val talk = ModifiersBuilders.Clickable.Builder().setId("talk").setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(
            ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(MainActivity::class.java.name)
                .addKeyToExtraMapping("talk", ActionBuilders.booleanExtra(true)).build()).build()).build()
        return LayoutElementBuilders.Column.Builder()
            .addContent(Button.Builder(this, talk).setIconContent("mic").setSize(dp(92f)).setContentDescription("Talk to Kish")
                .setButtonColors(ButtonColors(argb(0xFFF5F5F7.toInt()), argb(0xFF0A0A0B.toInt()))).build())
            .addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(14f)).build())
            .addContent(Text.Builder(this, "Talk to Kish").setTypography(Typography.TYPOGRAPHY_TITLE3).setColor(argb(0xFFF5F5F7.toInt())).build())
            .build()
    }

    private fun <T> now(value: T): ListenableFuture<T> = CallbackToFutureAdapter.getFuture { it.set(value); "tile" }
}
