package com.borderlessfullscreen;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class BorderlessFullscreenPluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(BorderlessFullscreenPlugin.class);
		RuneLite.main(args);
	}
}
