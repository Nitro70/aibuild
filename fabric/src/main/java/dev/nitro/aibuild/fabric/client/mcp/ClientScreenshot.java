package dev.nitro.aibuild.fabric.client.mcp;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import dev.nitro.aibuild.core.mcp.McpServer.ToolException;
import dev.nitro.aibuild.fabric.AiBuildMod;
import dev.nitro.aibuild.fabric.mcp.WorldBackend.Screenshot;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Grabs the game window the same way F2 does, scaled down for a model to look at.
 *
 * <p>The game writes PNG. When the JDK's image classes are present (they are in
 * the launcher's Java), it is re-encoded as JPEG, which is a fraction of the size
 * for a picture of terrain; otherwise the PNG goes as it is.
 */
public final class ClientScreenshot {

    private ClientScreenshot() {}

    public static Screenshot take(int maxWidth) throws Exception {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null) {
            throw new ToolException("No world is open, so there is nothing to take a picture of.");
        }
        String note = null;
        var open = client.gui.screen();
        if (open instanceof PauseScreen) {
            note = "The pause menu is open, so it covers the view. Ask the player to close it, or to press F3+P "
                    + "so the game stops pausing when it loses focus.";
        } else if (open != null) {
            note = "A menu is open on top of the view.";
        }

        CompletableFuture<byte[]> png = new CompletableFuture<>();
        int[] size = new int[2];
        client.execute(() -> {
            try {
                RenderTarget target = client.gameRenderer.mainRenderTarget();
                net.minecraft.client.Screenshot.takeScreenshot(target, image -> {
                    NativeImage scaled = null;
                    try {
                        NativeImage out = image;
                        if (image.getWidth() > maxWidth) {
                            int height = Math.max(1, Math.round(image.getHeight() * (maxWidth / (float) image.getWidth())));
                            scaled = new NativeImage(maxWidth, height, false);
                            image.resizeSubRectTo(0, 0, image.getWidth(), image.getHeight(), scaled);
                            out = scaled;
                        }
                        size[0] = out.getWidth();
                        size[1] = out.getHeight();
                        Path file = Files.createTempFile("aibuild-view", ".png");
                        try {
                            out.writeToFile(file);
                            png.complete(Files.readAllBytes(file));
                        } finally {
                            Files.deleteIfExists(file);
                        }
                    } catch (Throwable e) {
                        png.completeExceptionally(e);
                    } finally {
                        if (scaled != null) {
                            scaled.close();
                        }
                        image.close();
                    }
                });
            } catch (Throwable e) {
                png.completeExceptionally(e);
            }
        });

        byte[] bytes = png.get(15, TimeUnit.SECONDS);
        byte[] jpeg = toJpeg(bytes);
        if (jpeg != null) {
            return new Screenshot(jpeg, "image/jpeg", size[0], size[1], note);
        }
        return new Screenshot(bytes, "image/png", size[0], size[1], note);
    }

    /** @return null when the image classes are missing or anything goes wrong */
    private static byte[] toJpeg(byte[] png) {
        try {
            java.awt.image.BufferedImage source = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
            if (source == null) {
                return null;
            }
            java.awt.image.BufferedImage rgb = new java.awt.image.BufferedImage(
                    source.getWidth(), source.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
            // Copied pixel by pixel rather than drawn, so no graphics environment is
            // ever started inside the game.
            int[] pixels = source.getRGB(0, 0, source.getWidth(), source.getHeight(), null, 0, source.getWidth());
            rgb.setRGB(0, 0, source.getWidth(), source.getHeight(), pixels, 0, source.getWidth());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!javax.imageio.ImageIO.write(rgb, "jpg", out)) {
                return null;
            }
            return out.toByteArray();
        } catch (Throwable e) {
            AiBuildMod.LOGGER.debug("Screenshot stays PNG: {}", e.toString());
            return null;
        }
    }
}
