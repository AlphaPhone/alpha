package ai.alphacompute.os.overlay.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.alphacompute.os.overlay.ui.theme.LocalAlphaOverlayDockTokens

/**
 * Official lucide-react v1.0.0 vector paths (24x24 viewport, 2dp round stroke) and canonical
 * Alpha Compute starburst mark. Zero hand-drawn icon approximations.
 */
object AlphaLucideIcons {
    internal const val STARBURST_PATH: String =
        "M0 9.59625L66 67.54V66H67.7275L9.785 0H0V9.59625ZM66.6888 46.6063L75.2125 51.785L77.3925 66H79.1387L78.8712 54.0075L83.8825 57.0525L82.0975 66H83.9575L86.4587 58.6175L90.525 61.0887L87.5413 66H90.13L92.9075 62.535L97.1675 65.1237L96.0738 66H103.926L102.832 65.1237L107.092 62.535L109.87 66H112.459L109.475 61.0887L113.541 58.6175L116.043 66H117.902L116.118 57.0525L121.129 54.0075L120.861 66H122.607L124.787 51.785L133.311 46.6063L125.757 66H127.87L164.033 0H151.465L139.235 31.3975L126.327 41.7463L132.73 0H122.336L122.134 9.0625L110.397 28.38L105.324 2.94375L106.321 0H93.6787L94.6762 2.94375L89.6025 28.38L77.8662 9.0625L77.6637 0H67.27L73.6725 41.7463L60.765 31.3975L48.535 0H35.9675L72.13 66H74.2425L66.6888 46.6063ZM85.1075 50.9125L78.6862 45.765L78.2575 26.5675L87.6312 38.26L85.1075 50.9125ZM112.369 38.26L121.743 26.5675L121.314 45.765L114.893 50.9125L112.369 38.26ZM95.5275 59.2675L100 53.6888L104.473 59.2675L100 62.8525L95.5275 59.2675ZM102.832 50.155L108.344 43.28L111.776 53.4113L107.092 57.1662L102.832 50.155ZM88.2237 53.4113L91.6562 43.28L97.1675 50.155L92.9075 57.1662L88.2237 53.4113ZM94.1625 35.885L100 18.655L105.838 35.885L100 45.4938L94.1625 35.885ZM41.6625 73.5437L0 67.155V77.5612L8.82 77.7588L28.2313 89.5525L2.6725 94.65L0 93.745V106.255L2.6725 105.35L28.2313 110.448L8.82 122.241L0 122.439V132.845L41.6625 126.456L31.265 139.426L0 151.604V164.188L66 128.025V125.896L46.5475 133.474L51.7513 124.909L66 122.724V120.963L53.985 121.231L57.0438 116.196L66 117.982V116.109L58.6175 113.607L61.0988 109.521L66 112.499V109.89L62.5537 107.128L65.155 102.846L66 103.901V96.0987L65.155 97.1537L62.5537 92.8725L66 90.11V87.5013L61.0988 90.4788L58.6175 86.3925L66 83.8913V82.0175L57.0438 83.8037L53.985 78.7688L66 79.0375V77.2763L51.7513 75.0912L46.5475 66.5263L66 74.1038V71.975L0 35.8125V48.3963L31.265 60.5737L41.6625 73.5437ZM38.16 87.5713L26.4112 78.1525L45.7025 78.5837L50.875 85.035L38.16 87.5713ZM43.205 91.615L53.385 88.1663L57.1587 92.8725L50.1125 97.1537L43.205 91.615ZM53.6637 100L59.27 95.5062L62.8725 100L59.27 104.494L53.6637 100ZM38.16 112.429L50.875 114.965L45.7025 121.416L26.4112 121.848L38.16 112.429ZM53.385 111.834L43.205 108.385L50.1125 102.846L57.1587 107.128L53.385 111.834ZM35.7725 105.866L18.46 100L35.7725 94.1338L45.4275 100L35.7725 105.866ZM0 200H9.785L67.7275 134H66V132.46L0 190.404V200ZM72.13 134L35.9675 200H48.535L60.765 168.602L73.6725 158.254L67.27 200H77.6637L77.8662 190.938L89.6025 171.62L94.6762 197.056L93.6787 200H106.321L105.324 197.056L110.397 171.62L122.134 190.938L122.336 200H132.73L126.327 158.254L139.235 168.602L151.465 200H164.033L127.87 134H125.757L133.311 153.394L124.787 148.215L122.607 134H120.861L121.129 145.992L116.118 142.947L117.902 134H116.043L113.541 141.383L109.475 138.911L112.459 134H109.87L107.092 137.465L102.832 134.876L103.926 134H96.0738L97.1675 134.876L92.9075 137.465L90.13 134H87.5413L90.525 138.911L86.4587 141.383L83.9575 134H82.0975L83.8825 142.947L78.8712 145.992L79.1387 134H77.3925L75.2125 148.215L66.6888 153.394L74.2425 134H72.13ZM78.2575 173.432L78.6862 154.235L85.1075 149.087L87.6312 161.74L78.2575 173.432ZM121.743 173.432L112.369 161.74L114.893 149.087L121.314 154.235L121.743 173.432ZM95.5275 140.732L100 137.148L104.473 140.732L100 146.311L95.5275 140.732ZM92.9075 142.834L97.1675 149.845L91.6562 156.72L88.2237 146.589L92.9075 142.834ZM107.092 142.834L111.776 146.589L108.344 156.72L102.832 149.845L107.092 142.834ZM100 154.506L105.838 164.115L100 181.345L94.1625 164.115L100 154.506ZM200 0H190.215L132.273 66H134V67.54L200 9.59625V0ZM134 134H132.273L190.215 200H200V190.404L134 132.46V134ZM200 48.3963V35.8125L134 71.975V74.1038L153.452 66.5263L148.249 75.0912L134 77.2763V79.0375L146.015 78.7688L142.956 83.8037L134 82.0175V83.8913L141.383 86.3925L138.901 90.4788L134 87.5013V90.11L137.446 92.8725L134.845 97.1537L134 96.0987V103.901L134.845 102.846L137.446 107.128L134 109.89V112.499L138.901 109.521L141.383 113.607L134 116.109V117.982L142.956 116.196L146.015 121.231L134 120.963V122.724L148.249 124.909L153.452 133.474L134 125.896V128.025L200 164.188V151.604L168.735 139.426L158.337 126.456L200 132.845V122.439L191.18 122.241L171.769 110.448L197.327 105.35L200 106.255V93.745L197.327 94.65L171.769 89.5525L191.18 77.7588L200 77.5612V67.155L158.337 73.5437L168.735 60.5737L200 48.3963ZM140.73 104.494L137.128 100L140.73 95.5062L146.336 100L140.73 104.494ZM146.615 111.834L142.841 107.128L149.887 102.846L156.795 108.385L146.615 111.834ZM154.298 121.416L149.125 114.965L161.84 112.429L173.589 121.848L154.298 121.416ZM142.841 92.8725L146.615 88.1663L156.795 91.615L149.887 97.1537L142.841 92.8725ZM149.125 85.035L154.298 78.5837L173.589 78.1525L161.84 87.5713L149.125 85.035ZM164.227 94.1338L181.54 100L164.227 105.866L154.572 100L164.227 94.1338Z"

    val Starburst: ImageVector by lazy {
        ImageVector.Builder(
            name = "AlphaStarburst",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 200f,
            viewportHeight = 200f,
        ).apply {
            addPath(
                pathData = PathParser().parsePathString(STARBURST_PATH).toNodes(),
                pathFillType = PathFillType.EvenOdd,
                fill = SolidColor(Color.White),
            )
        }.build()
    }

    val Mic: ImageVector by lazy {
        lucide(
            "Mic",
            "M12 19v3",
            "M19 10v2a7 7 0 0 1-14 0v-2",
            "M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3z",
        )
    }

    val Globe: ImageVector by lazy {
        lucide(
            "Globe",
            "M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20z",
            "M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20",
            "M2 12h20",
        )
    }

    val MicOff: ImageVector by lazy {
        lucide(
            "MicOff",
            "M12 19v3",
            "M15 9.34V5a3 3 0 0 0-5.68-1.33",
            "M16.95 16.95A7 7 0 0 1 5 12v-2",
            "M18.89 13.23A7 7 0 0 0 19 12v-2",
            "m2 2 20 20",
            "M9 9v3a3 3 0 0 0 5.12 2.12",
        )
    }

    val ArrowUp: ImageVector by lazy {
        lucide(
            "ArrowUp",
            "m5 12 7-7 7 7",
            "M12 19V5",
        )
    }

    val Pause: ImageVector by lazy {
        lucide(
            "Pause",
            "M15 3h3a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1h-3a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1z",
            "M6 3h3a1 1 0 0 1 1 1v16a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1z",
        )
    }

    val Play: ImageVector by lazy {
        lucide(
            "Play",
            "M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z",
        )
    }

    val SquareFilled: ImageVector by lazy {
        ImageVector.Builder(
            name = "SquareFilled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            addPath(
                pathData = PathParser().parsePathString(
                    "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z",
                ).toNodes(),
                fill = SolidColor(Color.White),
            )
        }.build()
    }

    val Close: ImageVector by lazy {
        lucide("X", "M18 6 6 18", "m6 6 12 12")
    }

    val ChevronUp: ImageVector by lazy {
        lucide("ChevronUp", "m18 15-6-6-6 6")
    }

    val ChevronDown: ImageVector by lazy {
        lucide("ChevronDown", "m6 9 6 6 6-6")
    }

    val Volume2: ImageVector by lazy {
        lucide(
            "Volume2",
            "M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z",
            "M16 9a5 5 0 0 1 0 6",
            "M19.364 18.364a9 9 0 0 0 0-12.728",
        )
    }

    val VolumeX: ImageVector by lazy {
        lucide(
            "VolumeX",
            "M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z",
            "M22 9L16 15",
            "M16 9L22 15",
        )
    }

    val Keyboard: ImageVector by lazy {
        lucide(
            "Keyboard",
            "M10 8h.01",
            "M12 12h.01",
            "M14 8h.01",
            "M16 12h.01",
            "M18 8h.01",
            "M6 8h.01",
            "M7 16h10",
            "M8 12h.01",
            "M4 4h16a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z",
        )
    }

    val Plus: ImageVector by lazy {
        lucide("Plus", "M5 12h14", "M12 5v14")
    }

    val Camera: ImageVector by lazy {
        lucide(
            "Camera",
            "M13.997 4a2 2 0 0 1 1.76 1.05l.486.9A2 2 0 0 0 18.003 7H20a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2h1.997a2 2 0 0 0 1.759-1.048l.489-.904A2 2 0 0 1 10.004 4z",
            "M12 10a3 3 0 1 0 0 6a3 3 0 1 0 0-6z",
        )
    }

    val AudioLines: ImageVector by lazy {
        lucide(
            "AudioLines",
            "M2 10v3",
            "M6 6v11",
            "M10 3v18",
            "M14 8v7",
            "M18 5v13",
            "M22 10v3",
        )
    }

    val Eye: ImageVector by lazy {
        lucide(
            "Eye",
            "M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0",
            "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6z",
        )
    }

    val PictureInPicture2: ImageVector by lazy {
        lucide(
            "PictureInPicture2",
            "M21 9V6a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2v10c0 1.1.9 2 2 2h4",
            "M14 13h6a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2h-6a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2z",
        )
    }

    val ShieldAlert: ImageVector by lazy {
        lucide(
            "ShieldAlert",
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
            "M12 8v4",
            "M12 16h.01",
        )
    }

    val Shield: ImageVector by lazy {
        lucide(
            "Shield",
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
        )
    }

    val ShieldCheck: ImageVector by lazy {
        lucide(
            "ShieldCheck",
            "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
            "m9 12 2 2 4-4",
        )
    }

    val Lock: ImageVector by lazy {
        lucide(
            "Lock",
            "M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z",
            "M7 11V7a5 5 0 0 1 10 0v4",
        )
    }

    val CircleCheck: ImageVector by lazy {
        lucide(
            "CircleCheck",
            "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20z",
            "m9 12 2 2 4-4",
        )
    }

    val CirclePause: ImageVector by lazy {
        lucide(
            "CirclePause",
            "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20z",
            "M10 15V9",
            "M14 15V9",
        )
    }

    val CircleAlert: ImageVector by lazy {
        lucide(
            "CircleAlert",
            "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20z",
            "M12 8v4",
            "M12 16h.01",
        )
    }

    val CreditCard: ImageVector by lazy {
        lucide(
            "CreditCard",
            "M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z",
            "M2 10h20",
        )
    }

    val SlidersHorizontal: ImageVector by lazy {
        lucide(
            "SlidersHorizontal",
            "M10 5H3",
            "M12 19H3",
            "M14 3v4",
            "M16 17v4",
            "M21 12h-9",
            "M21 19h-5",
            "M21 5h-7",
            "M8 10v4",
            "M8 12H3",
        )
    }

    val Puzzle: ImageVector by lazy {
        lucide(
            "Puzzle",
            "M15.39 4.39a1 1 0 0 0 1.68-.474 2.5 2.5 0 1 1 3.014 3.015 1 1 0 0 0-.474 1.68l1.683 1.682a2.414 2.414 0 0 1 0 3.414L19.61 15.39a1 1 0 0 1-1.68-.474 2.5 2.5 0 1 0-3.014 3.015 1 1 0 0 1 .474 1.68l-1.683 1.682a2.414 2.414 0 0 1-3.414 0L8.61 19.61a1 1 0 0 0-1.68.474 2.5 2.5 0 1 1-3.014-3.015 1 1 0 0 0 .474-1.68l-1.683-1.682a2.414 2.414 0 0 1 0-3.414L4.39 8.61a1 1 0 0 1 1.68.474 2.5 2.5 0 1 0 3.014-3.015 1 1 0 0 1-.474-1.68l1.683-1.682a2.414 2.414 0 0 1 3.414 0z",
        )
    }

    val Pointer: ImageVector by lazy {
        lucide(
            "Pointer",
            "M22 14a8 8 0 0 1-8 8",
            "M18 11v-1a2 2 0 0 0-2-2a2 2 0 0 0-2 2",
            "M14 10V9a2 2 0 0 0-2-2a2 2 0 0 0-2 2v1",
            "M10 9.5V4a2 2 0 0 0-2-2a2 2 0 0 0-2 2v10",
            "M18 11a2 2 0 1 1 4 0v3a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.86-5.99-2.34l-3.6-3.6a2 2 0 0 1 2.83-2.82L7 15",
        )
    }

    val Layers: ImageVector by lazy {
        lucide(
            "Layers",
            "M12.83 2.18a2 2 0 0 0-1.66 0L2.6 6.08a1 1 0 0 0 0 1.83l8.58 3.91a2 2 0 0 0 1.66 0l8.58-3.9a1 1 0 0 0 0-1.83z",
            "M2 12a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 12",
            "M2 17a1 1 0 0 0 .58.91l8.6 3.91a2 2 0 0 0 1.65 0l8.58-3.9A1 1 0 0 0 22 17",
        )
    }

    val Waypoints: ImageVector by lazy {
        lucide(
            "Waypoints",
            "m10.586 5.414-5.172 5.172",
            "m18.586 13.414-5.172 5.172",
            "M6 12h12",
            "M12 18a2 2 0 1 0 0 4a2 2 0 1 0 0-4z",
            "M12 2a2 2 0 1 0 0 4a2 2 0 1 0 0-4z",
            "M20 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4z",
            "M4 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4z",
        )
    }

    val Image: ImageVector by lazy {
        lucide(
            "Image",
            "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z",
            "M9 7a2 2 0 1 0 0 4a2 2 0 1 0 0-4z",
            "m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21",
        )
    }

    val MessageSquare: ImageVector by lazy {
        lucide(
            "MessageSquare",
            "M22 17a2 2 0 0 1-2 2H6.828a2 2 0 0 0-1.414.586l-2.202 2.202A.71.71 0 0 1 2 21.286V5a2 2 0 0 1 2-2h16a2 2 0 0 1 2 2z",
        )
    }

    val Users: ImageVector by lazy {
        lucide(
            "Users",
            "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2",
            "M16 3.128a4 4 0 0 1 0 7.744",
            "M22 21v-2a4 4 0 0 0-3-3.87",
            "M9 3a4 4 0 1 0 0 8a4 4 0 1 0 0-8z",
        )
    }

    val Newspaper: ImageVector by lazy {
        lucide(
            "Newspaper",
            "M15 18h-5",
            "M18 14h-8",
            "M4 22h16a2 2 0 0 0 2-2V4a2 2 0 0 0-2-2H8a2 2 0 0 0-2 2v16a2 2 0 0 1-4 0v-9a2 2 0 0 1 2-2h2",
            "M11 6h6a1 1 0 0 1 1 1v2a1 1 0 0 1-1 1h-6a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z",
        )
    }

    val Tag: ImageVector by lazy {
        lucide(
            "Tag",
            "M12.586 2.586A2 2 0 0 0 11.172 2H4a2 2 0 0 0-2 2v7.172a2 2 0 0 0 .586 1.414l8.704 8.704a2.426 2.426 0 0 0 3.42 0l6.58-6.58a2.426 2.426 0 0 0 0-3.42z",
            "M7.5 7a.5.5 0 1 0 0 1a.5.5 0 1 0 0-1z",
        )
    }

    val Bell: ImageVector by lazy {
        lucide(
            "Bell",
            "M10.268 21a2 2 0 0 0 3.464 0",
            "M3.262 15.326A1 1 0 0 0 4 17h16a1 1 0 0 0 .74-1.673C19.41 13.956 18 12.499 18 8A6 6 0 0 0 6 8c0 4.499-1.411 5.956-2.738 7.326",
        )
    }

    val Maximize2: ImageVector by lazy {
        lucide(
            "Maximize2",
            "M15 3h6v6",
            "m21 3-7 7",
            "m3 21 7-7",
            "M9 21H3v-6",
        )
    }

    val Minimize2: ImageVector by lazy {
        lucide(
            "Minimize2",
            "m14 10 7-7",
            "M20 10h-6V4",
            "m3 21 7-7",
            "M4 14h6v6",
        )
    }

    val CornerUpLeft: ImageVector by lazy {
        lucide(
            "CornerUpLeft",
            "M20 20v-7a4 4 0 0 0-4-4H4",
            "M9 14 4 9l5-5",
        )
    }

    val Copy: ImageVector by lazy {
        lucide(
            "Copy",
            "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z",
            "M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2",
        )
    }

    val Pencil: ImageVector by lazy {
        lucide(
            "Pencil",
            "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z",
            "m15 5 4 4",
        )
    }

    val Ellipsis: ImageVector by lazy {
        lucide(
            "Ellipsis",
            "M12 11a1 1 0 1 0 0 2a1 1 0 1 0 0-2z",
            "M19 11a1 1 0 1 0 0 2a1 1 0 1 0 0-2z",
            "M5 11a1 1 0 1 0 0 2a1 1 0 1 0 0-2z",
        )
    }

    val GitBranch: ImageVector by lazy {
        lucide(
            "GitBranch",
            "M6 3v12",
            "M18 3a3 3 0 1 0 0 6a3 3 0 1 0 0-6z",
            "M6 15a3 3 0 1 0 0 6a3 3 0 1 0 0-6z",
            "M18 9a9 9 0 0 1-9 9",
        )
    }

    val ArrowLeft: ImageVector by lazy {
        lucide(
            "ArrowLeft",
            "m12 19-7-7 7-7",
            "M19 12H5",
        )
    }

    val FileText: ImageVector by lazy {
        lucide(
            "FileText",
            "M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z",
            "M14 2v5a1 1 0 0 0 1 1h5",
            "M10 9H8",
            "M16 13H8",
            "M16 17H8",
        )
    }

    val Scan: ImageVector by lazy {
        lucide(
            "Scan",
            "M3 7V5a2 2 0 0 1 2-2h2",
            "M17 3h2a2 2 0 0 1 2 2v2",
            "M21 17v2a2 2 0 0 1-2 2h-2",
            "M7 21H5a2 2 0 0 1-2-2v-2",
        )
    }

    val Search: ImageVector by lazy {
        lucide(
            "Search",
            "M11 3a8 8 0 1 0 0 16a8 8 0 1 0 0-16z",
            "m21 21-4.34-4.34",
        )
    }

    val allIcons: List<ImageVector>
        get() = listOf(
            Starburst,
            Mic,
            MicOff,
            ArrowUp,
            Pause,
            Play,
            SquareFilled,
            Close,
            ChevronUp,
            ChevronDown,
            Volume2,
            VolumeX,
            Keyboard,
            Plus,
            Camera,
            AudioLines,
            Eye,
            PictureInPicture2,
            ShieldAlert,
            Shield,
            ShieldCheck,
            Lock,
            CircleCheck,
            CirclePause,
            CircleAlert,
            CreditCard,
            SlidersHorizontal,
            Puzzle,
            Pointer,
            Layers,
            Waypoints,
            Image,
            MessageSquare,
            Users,
            Newspaper,
            Tag,
            Bell,
            Maximize2,
            Minimize2,
            CornerUpLeft,
            Copy,
            Pencil,
            Ellipsis,
            GitBranch,
            ArrowLeft,
            FileText,
            Scan,
            Search,
        )

    private fun lucide(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            for (path in paths) {
                addPath(
                    pathData = PathParser().parsePathString(path).toNodes(),
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}

/** Circular Alpha Blue badge framing the canonical white Alpha Compute starburst scaled 1.18x. */
@Composable
fun AlphaStarburstBadge(
    size: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalAlphaOverlayDockTokens.current
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(tokens.alphaBlue),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = AlphaLucideIcons.Starburst,
            contentDescription = null,
            tint = tokens.onAlphaBlue,
            modifier = Modifier
                .fillMaxSize()
                .scale(1.18f),
        )
    }
}
