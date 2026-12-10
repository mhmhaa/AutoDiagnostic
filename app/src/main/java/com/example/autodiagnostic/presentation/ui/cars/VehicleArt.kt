package com.example.autodiagnostic.presentation.ui.cars

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.autodiagnostic.R
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.data.VehicleBody
import com.example.autodiagnostic.data.VehiclePaint

private data class PaintArt(
    @DrawableRes val blue: Int,
    @DrawableRes val silver: Int,
    @DrawableRes val graphite: Int,
    @DrawableRes val white: Int,
    @DrawableRes val red: Int,
    @DrawableRes val green: Int
) {
    @DrawableRes
    operator fun get(paint: VehiclePaint): Int = when (paint) {
        VehiclePaint.BLUE -> blue
        VehiclePaint.SILVER -> silver
        VehiclePaint.GRAPHITE -> graphite
        VehiclePaint.WHITE -> white
        VehiclePaint.RED -> red
        VehiclePaint.GREEN -> green
    }
}

@DrawableRes
private fun vehicleImage(body: VehicleBody, paint: VehiclePaint): Int = carDrawables.getValue(body)[paint]

@Composable
internal fun VehicleIllustration(appearance: VehicleAppearance, modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(vehicleImage(appearance.body ?: VehicleBody.SEDAN, appearance.paint)),
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Fit
    )
}

private val carDrawables = mapOf(
    VehicleBody.SEDAN to PaintArt(
        blue = R.drawable.vehicle_sedan_blue,
        silver = R.drawable.vehicle_sedan_silver,
        graphite = R.drawable.vehicle_sedan_graphite,
        white = R.drawable.vehicle_sedan_white,
        red = R.drawable.vehicle_sedan_red,
        green = R.drawable.vehicle_sedan_green
    ),
    VehicleBody.HATCHBACK to PaintArt(
        blue = R.drawable.vehicle_hatchback_blue,
        silver = R.drawable.vehicle_hatchback_silver,
        graphite = R.drawable.vehicle_hatchback_graphite,
        white = R.drawable.vehicle_hatchback_white,
        red = R.drawable.vehicle_hatchback_red,
        green = R.drawable.vehicle_hatchback_green
    ),
    VehicleBody.WAGON to PaintArt(
        blue = R.drawable.vehicle_wagon_blue,
        silver = R.drawable.vehicle_wagon_silver,
        graphite = R.drawable.vehicle_wagon_graphite,
        white = R.drawable.vehicle_wagon_white,
        red = R.drawable.vehicle_wagon_red,
        green = R.drawable.vehicle_wagon_green
    ),
    VehicleBody.SUV to PaintArt(
        blue = R.drawable.vehicle_suv_blue,
        silver = R.drawable.vehicle_suv_silver,
        graphite = R.drawable.vehicle_suv_graphite,
        white = R.drawable.vehicle_suv_white,
        red = R.drawable.vehicle_suv_red,
        green = R.drawable.vehicle_suv_green
    ),
    VehicleBody.PICKUP to PaintArt(
        blue = R.drawable.vehicle_pickup_blue,
        silver = R.drawable.vehicle_pickup_silver,
        graphite = R.drawable.vehicle_pickup_graphite,
        white = R.drawable.vehicle_pickup_white,
        red = R.drawable.vehicle_pickup_red,
        green = R.drawable.vehicle_pickup_green
    ),
    VehicleBody.COUPE to PaintArt(
        blue = R.drawable.vehicle_coupe_blue,
        silver = R.drawable.vehicle_coupe_silver,
        graphite = R.drawable.vehicle_coupe_graphite,
        white = R.drawable.vehicle_coupe_white,
        red = R.drawable.vehicle_coupe_red,
        green = R.drawable.vehicle_coupe_green
    ),
    VehicleBody.MINIVAN to PaintArt(
        blue = R.drawable.vehicle_minivan_blue,
        silver = R.drawable.vehicle_minivan_silver,
        graphite = R.drawable.vehicle_minivan_graphite,
        white = R.drawable.vehicle_minivan_white,
        red = R.drawable.vehicle_minivan_red,
        green = R.drawable.vehicle_minivan_green
    )
)

@Composable
internal fun AddVehicleEmblem(modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(106.dp)) {
            val middle = center + Offset(8.dp.toPx(), 0f)
            val halfSide = size.minDimension * 0.34f
            val top = middle.y - halfSide
            val left = middle.x - halfSide
            val arm = halfSide * 0.56f
            val round = halfSide * 0.23f
            val corner = Path().apply {
                moveTo(left, top + arm)
                lineTo(left, top + round)
                quadraticTo(left, top, left + round, top)
                lineTo(left + arm, top)
            }
            val stroke = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
            val blue = Color(0xFF588BC8)
            val plus = blue.copy(alpha = 0.45f)
            val cross = 11.dp.toPx()
            rotate(-12f, middle) {
                repeat(4) { index ->
                    rotate(index * 90f, middle) { drawPath(corner, blue, style = stroke) }
                }
                val horizontal = Offset(cross, 0f)
                val vertical = Offset(0f, cross)
                drawLine(plus, middle - horizontal, middle + horizontal, 2.8.dp.toPx(), StrokeCap.Round)
                drawLine(plus, middle - vertical, middle + vertical, 2.8.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}
