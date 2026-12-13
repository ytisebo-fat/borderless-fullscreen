/*
 * Copyright (c) 2026, ytisebo-fat
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.borderlessfullscreen;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.ui.FlatTitlePane;
import com.google.inject.Provides;
import java.awt.Canvas;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.ComponentListener;
import java.util.HashMap;
import java.util.Map;
import javax.inject.Inject;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JMenuBar;
import javax.swing.JOptionPane;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.Border;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.config.RuneLiteConfig;
import net.runelite.client.input.KeyManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.HotkeyListener;
import net.runelite.client.util.ImageUtil;
import net.runelite.client.util.OSType;

/**
 * Borderless fullscreen without recreating the window.
 *
 * The window is never disposed, so the game canvas (and the GPU plugin's OpenGL context on it) is left alone.
 * Instead, RuneLite's own title bar is collapsed to zero height, the client toolbar and window border are hidden,
 * and the window is sized so that its content covers the screen exactly. Everything is put back when turned off.
 */
@Slf4j
@PluginDescriptor(
	name = "Borderless Fullscreen",
	description = "Fills the whole screen with the game, without title bar or borders. Toggle with Alt+Enter",
	tags = {"fullscreen", "full screen", "borderless", "window", "screen"}
)
public class BorderlessFullscreenPlugin extends Plugin
{
	private static final String KEY_WAS_FULLSCREEN = "wasFullscreen";
	private static final String KEY_RESTORE_BOUNDS = "restoreBounds";
	private static final int CHECK_INTERVAL_MS = 500;
	// More corrections than this within one check interval means the window won't take the size, so stop trying
	private static final int MAX_CORRECTIONS_PER_INTERVAL = 4;
	private static final String[] TITLE_BAR_PROPERTIES = {
		FlatClientProperties.TITLE_BAR_SHOW_ICON,
		FlatClientProperties.TITLE_BAR_SHOW_ICONIFFY,
		FlatClientProperties.TITLE_BAR_SHOW_MAXIMIZE,
		FlatClientProperties.TITLE_BAR_SHOW_CLOSE,
	};

	@Inject
	private Client client;

	@Inject
	private ConfigManager configManager;

	@Inject
	private KeyManager keyManager;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private RuneLiteConfig runeLiteConfig;

	@Inject
	private BorderlessFullscreenConfig config;

	private final HotkeyListener hotkeyListener = new HotkeyListener(() -> config.hotkey())
	{
		@Override
		public void hotkeyPressed()
		{
			SwingUtilities.invokeLater(BorderlessFullscreenPlugin.this::toggle);
		}
	};

	private final ComponentListener frameListener = new ComponentAdapter()
	{
		@Override
		public void componentResized(ComponentEvent e)
		{
			scheduleFit();
		}

		@Override
		public void componentMoved(ComponentEvent e)
		{
			scheduleFit();
		}
	};

	private final Timer timer = new Timer(CHECK_INTERVAL_MS, e -> onTimer());

	private NavigationButton navButton;

	// Everything below is only touched on the Swing event thread
	private JFrame frame;
	private boolean active;
	private boolean pendingStart;
	private boolean fitQueued;
	private int corrections;
	private Rectangle failedTarget;

	// What we changed, so it can be put back exactly
	private Rectangle restoreBounds;
	private boolean restoreMaximized;
	private boolean captureRestoreBounds;
	private FlatTitlePane titlePane;
	private boolean titlePaneSizeWasSet;
	private Dimension savedTitlePaneSize;
	private JMenuBar hiddenMenuBar;
	private Border savedBorder;
	private final Map<String, Object> savedClientProperties = new HashMap<>();

	@Provides
	BorderlessFullscreenConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(BorderlessFullscreenConfig.class);
	}

	@Override
	protected void startUp()
	{
		navButton = NavigationButton.builder()
			.tooltip("Fullscreen")
			.icon(ImageUtil.loadImageResource(getClass(), "fullscreen.png"))
			.onClick(() -> SwingUtilities.invokeLater(this::toggle))
			.build();
		clientToolbar.addNavigation(navButton);

		hotkeyListener.setEnabledOnLoginScreen(true);
		keyManager.registerKeyListener(hotkeyListener);

		if (config.rememberFullscreen()
			&& Boolean.parseBoolean(configManager.getConfiguration(BorderlessFullscreenConfig.GROUP, KEY_WAS_FULLSCREEN)))
		{
			// The window may not be visible yet, so wait for it
			SwingUtilities.invokeLater(() ->
			{
				pendingStart = true;
				timer.start();
			});
		}
	}

	@Override
	protected void shutDown()
	{
		keyManager.unregisterKeyListener(hotkeyListener);
		clientToolbar.removeNavigation(navButton);
		navButton = null;

		SwingUtilities.invokeLater(() ->
		{
			pendingStart = false;
			timer.stop();
			if (active)
			{
				exitFullscreen();
			}
		});
	}

	private void toggle()
	{
		if (active)
		{
			exitFullscreen();
		}
		else if (pendingStart)
		{
			pendingStart = false;
			timer.stop();
			configManager.unsetConfiguration(BorderlessFullscreenConfig.GROUP, KEY_WAS_FULLSCREEN);
		}
		else
		{
			enterFullscreen(false);
		}
	}

	private void onTimer()
	{
		if (pendingStart)
		{
			JFrame f = findFrame();
			if (f != null && f.isShowing())
			{
				pendingStart = false;
				enterFullscreen(true);
			}
		}
		else if (active)
		{
			corrections = 0;
			fit();
		}

		if (!active && !pendingStart)
		{
			timer.stop();
		}
	}

	private void enterFullscreen(boolean fromLastSession)
	{
		JFrame f = findFrame();
		if (f == null || !f.isShowing())
		{
			return;
		}

		if (OSType.getOSType() == OSType.MacOS)
		{
			configManager.unsetConfiguration(BorderlessFullscreenConfig.GROUP, KEY_WAS_FULLSCREEN);
			showMessage(f, "Borderless Fullscreen does not work on macOS.\n"
				+ "Use the green button in the top left of the window instead.");
			return;
		}

		JRootPane rootPane = f.getRootPane();
		FlatTitlePane tp = findTitlePane(rootPane);
		if (tp == null)
		{
			showMessage(f, "Borderless Fullscreen needs RuneLite's own title bar.\n"
				+ "Turn on \"Enable custom window chrome\" in the RuneLite settings (Window settings),\n"
				+ "then restart RuneLite.");
			configManager.unsetConfiguration(BorderlessFullscreenConfig.GROUP, KEY_WAS_FULLSCREEN);
			return;
		}

		frame = f;
		boolean maximized = (f.getExtendedState() & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH;
		if (!(fromLastSession && loadRestoreBounds()))
		{
			restoreMaximized = maximized;
			restoreBounds = maximized ? null : f.getBounds();
		}

		// Collapse RuneLite's title bar and hide its buttons, so nothing is left at the top of the window
		titlePane = tp;
		titlePaneSizeWasSet = tp.isPreferredSizeSet();
		savedTitlePaneSize = titlePaneSizeWasSet ? tp.getPreferredSize() : null;
		tp.setPreferredSize(new Dimension(0, 0));
		savedClientProperties.clear();
		for (String key : TITLE_BAR_PROPERTIES)
		{
			savedClientProperties.put(key, rootPane.getClientProperty(key));
			rootPane.putClientProperty(key, false);
		}

		// The client toolbar lives in the title bar, hide it too
		JMenuBar menuBar = f.getJMenuBar();
		if (menuBar != null && menuBar.isVisible())
		{
			menuBar.setVisible(false);
			hiddenMenuBar = menuBar;
		}

		// RuneLite draws a border around the game when the window is not maximized
		Container content = f.getContentPane();
		if (content instanceof JComponent)
		{
			savedBorder = ((JComponent) content).getBorder();
			((JComponent) content).setBorder(null);
		}

		// No resize handles at the edges of the screen
		f.setResizable(false);

		active = true;
		corrections = 0;
		failedTarget = null;
		f.addComponentListener(frameListener);
		configManager.setConfiguration(BorderlessFullscreenConfig.GROUP, KEY_WAS_FULLSCREEN, "true");
		timer.start();

		if (maximized)
		{
			// Fitting only works on a normal window. Un-maximizing resizes the window, which triggers the first fit;
			// remember the normal size at that moment so it can be restored later.
			captureRestoreBounds = restoreBounds == null;
			f.setExtendedState(f.getExtendedState() & ~Frame.MAXIMIZED_BOTH);
		}
		else
		{
			captureRestoreBounds = false;
			saveRestoreBounds();
			fit();
		}

		Canvas canvas = client.getCanvas();
		if (canvas != null)
		{
			canvas.requestFocusInWindow();
		}
		log.debug("Fullscreen on");
	}

	private void exitFullscreen()
	{
		active = false;
		captureRestoreBounds = false;
		timer.stop();
		configManager.unsetConfiguration(BorderlessFullscreenConfig.GROUP, KEY_WAS_FULLSCREEN);

		JFrame f = frame;
		frame = null;
		if (f == null)
		{
			return;
		}

		f.removeComponentListener(frameListener);

		JRootPane rootPane = f.getRootPane();
		for (Map.Entry<String, Object> e : savedClientProperties.entrySet())
		{
			rootPane.putClientProperty(e.getKey(), e.getValue());
		}
		savedClientProperties.clear();

		if (titlePane != null)
		{
			titlePane.setPreferredSize(titlePaneSizeWasSet ? savedTitlePaneSize : null);
			titlePane = null;
		}

		if (hiddenMenuBar != null)
		{
			hiddenMenuBar.setVisible(true);
			hiddenMenuBar = null;
		}

		Container content = f.getContentPane();
		if (content instanceof JComponent)
		{
			((JComponent) content).setBorder(savedBorder);
		}
		savedBorder = null;

		f.setResizable(!runeLiteConfig.lockWindowSize());

		if (restoreBounds != null)
		{
			f.setBounds(restoreBounds);
			if (!isOnScreen(restoreBounds))
			{
				f.setLocationRelativeTo(null);
			}
		}
		if (restoreMaximized)
		{
			f.setExtendedState(f.getExtendedState() | Frame.MAXIMIZED_BOTH);
		}

		f.validate();
		f.repaint();
		log.debug("Fullscreen off");
	}

	private void scheduleFit()
	{
		if (!active || fitQueued)
		{
			return;
		}

		fitQueued = true;
		SwingUtilities.invokeLater(() ->
		{
			fitQueued = false;
			fit();
		});
	}

	/**
	 * Sizes the window so its content covers the screen it is on. Anything outside the content
	 * (invisible window borders) ends up just outside the screen, like with a maximized window.
	 * Also called regularly, which handles resolution changes and RuneLite resizing the window
	 * (for example when the side panel opens).
	 */
	private void fit()
	{
		JFrame f = frame;
		if (!active || f == null || !f.isShowing())
		{
			return;
		}

		if ((f.getExtendedState() & Frame.MAXIMIZED_BOTH) != 0)
		{
			// Maximized by Windows (e.g. Win+Up). Go back to normal, the resulting resize brings us back here.
			f.setExtendedState(f.getExtendedState() & ~Frame.MAXIMIZED_BOTH);
			return;
		}

		if (captureRestoreBounds)
		{
			captureRestoreBounds = false;
			restoreBounds = f.getBounds();
			saveRestoreBounds();
		}

		// RuneLite puts its border back when the window state changes
		Container content = f.getContentPane();
		if (content instanceof JComponent && ((JComponent) content).getBorder() != null)
		{
			((JComponent) content).setBorder(null);
		}

		f.validate();

		Rectangle screen = f.getGraphicsConfiguration().getBounds();
		Point offset = SwingUtilities.convertPoint(content, 0, 0, f);
		int right = f.getWidth() - offset.x - content.getWidth();
		int bottom = f.getHeight() - offset.y - content.getHeight();
		Rectangle target = new Rectangle(
			screen.x - offset.x,
			screen.y - offset.y,
			screen.width + offset.x + right,
			screen.height + offset.y + bottom);

		Rectangle current = f.getBounds();
		if (target.equals(current))
		{
			return;
		}

		if (target.equals(failedTarget))
		{
			return;
		}

		if (++corrections > MAX_CORRECTIONS_PER_INTERVAL)
		{
			// The window keeps ending up somewhere else, don't fight it
			log.debug("Window does not accept bounds {}, currently {}", target, current);
			failedTarget = target;
			return;
		}

		f.setBounds(target);
	}

	private void saveRestoreBounds()
	{
		String value = (restoreBounds == null ? "" : restoreBounds.x + ":" + restoreBounds.y + ":"
			+ restoreBounds.width + ":" + restoreBounds.height) + ":" + (restoreMaximized ? "max" : "normal");
		configManager.setConfiguration(BorderlessFullscreenConfig.GROUP, KEY_RESTORE_BOUNDS, value);
	}

	/**
	 * Loads the window size from before fullscreen, saved in an earlier session.
	 */
	private boolean loadRestoreBounds()
	{
		String value = configManager.getConfiguration(BorderlessFullscreenConfig.GROUP, KEY_RESTORE_BOUNDS);
		if (value == null)
		{
			return false;
		}

		String[] parts = value.split(":");
		try
		{
			restoreMaximized = "max".equals(parts[parts.length - 1]);
			restoreBounds = parts.length >= 5
				? new Rectangle(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
				Integer.parseInt(parts[2]), Integer.parseInt(parts[3]))
				: null;
			return true;
		}
		catch (NumberFormatException e)
		{
			return false;
		}
	}

	private JFrame findFrame()
	{
		Canvas canvas = client.getCanvas();
		if (canvas == null)
		{
			return null;
		}

		Window window = SwingUtilities.getWindowAncestor(canvas);
		return window instanceof JFrame ? (JFrame) window : null;
	}

	private static FlatTitlePane findTitlePane(JRootPane rootPane)
	{
		for (Component c : rootPane.getLayeredPane().getComponents())
		{
			if (c instanceof FlatTitlePane)
			{
				return (FlatTitlePane) c;
			}
		}
		return null;
	}

	private static boolean isOnScreen(Rectangle bounds)
	{
		for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices())
		{
			if (device.getDefaultConfiguration().getBounds().intersects(bounds))
			{
				return true;
			}
		}
		return false;
	}

	private static void showMessage(Component parent, String message)
	{
		JOptionPane.showMessageDialog(parent, message, "Borderless Fullscreen", JOptionPane.INFORMATION_MESSAGE);
	}
}
