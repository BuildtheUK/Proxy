package org.btuk.proxy.core.config;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;

public class Config {

    private final ConfigurationFile config;

    public Config(File dataFolder, String fileName) throws IOException {
        config = new YamlConfigurationFile(getClass().getClassLoader().getResourceAsStream(fileName), new File(dataFolder, fileName));
    }

    public String getString(String path) {
        return config.getString(path);
    }

    public String getString(String path, String defaultValue) {
        return config.getString(path, defaultValue);
    }

    public int getInt(String path) {
        return config.getInt(path);
    }

    public int getInt(String path, int defaultValue) {
        return config.getInt(path, defaultValue);
    }

    public boolean getBoolean(String path) {
        return config.getBoolean(path);
    }

    public boolean getBoolean(String path, boolean defaultValue) {
        return config.getBoolean(path, defaultValue);
    }

    public List<Long> getLongArray(String path) {
        return config.getLongArray(path);
    }

    public long getLong(String path) {
        return config.getLong(path);
    }

    public double getDouble(String path) {
        return config.getDouble(path);
    }

    public double getDouble(String path, double defaultValue) {
        return config.getDouble(path, defaultValue);
    }

    public List<ConfigSocket> getSockets(String path) {
        return config.getSockets(path);
    }

    public List<Map<String, Object>> getList(String path) {
        return config.getList(path);
    }
}
