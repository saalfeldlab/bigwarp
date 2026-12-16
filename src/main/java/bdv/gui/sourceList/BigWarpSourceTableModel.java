/*-
 * #%L
 * BigWarp plugin for Fiji.
 * %%
 * Copyright (C) 2015 - 2025 Howard Hughes Medical Institute.
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 2 of the
 * License, or (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-2.0.html>.
 * #L%
 */
package bdv.gui.sourceList;

import java.awt.Component;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.function.Function;
import java.util.function.Supplier;

import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JTable;
import javax.swing.UIManager;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.TableCellRenderer;

import org.janelia.saalfeldlab.n5.N5URI;
import org.janelia.saalfeldlab.n5.imglib2.N5DisplacementField;
import org.janelia.saalfeldlab.n5.universe.factory.N5Factory;
import org.janelia.saalfeldlab.n5.universe.metadata.N5Metadata;

import bdv.gui.BigWarpInitDialog;
import bigwarp.transforms.NgffTransformations;
import net.imglib2.realtransform.RealTransform;

public class BigWarpSourceTableModel extends AbstractTableModel
{

	private static final long serialVersionUID = 5923947651732788341L;

	public static enum SourceType { IMAGEPLUS, DATASET, URL };
	protected final static String[] colNames = new String[] { "Name", "Location", "Moving", "Transform", " " };

	protected final String[] columnNames;
	protected final ArrayList<SourceRow> sources;
	protected final ArrayList<RemoveRowButton> rmRowButtons;

	// not displayed
	protected final ArrayList<N5Metadata> metadataList;

	protected static int nameColIdx = 0;
	protected static int locationColIdx = 1;
	protected static int movingColIdx = 2;
	protected static int transformColIdx = 3;
	protected static int removeColIdx = 4;

	/**
	 * Storage format extensions removed from a container's file name when it is used as a
	 * source's default name, longest first so ".ome.zarr" is removed whole.
	 */
	private static final String[] CONTAINER_EXTENSIONS = { ".ome.zarr", ".zarr", ".n5", ".hdf5", ".h5" };

	protected Function<String,String> transformChangedCallback;

	private Component container;

	public BigWarpSourceTableModel()
	{
		this(null);
	}

	public BigWarpSourceTableModel(final Function<String, String> transformChangedCallback) {

		super();
		columnNames = colNames;
		sources = new ArrayList<>();
		rmRowButtons = new ArrayList<>();
		metadataList = new ArrayList<>();
		this.transformChangedCallback = transformChangedCallback;
	}

	/**
	 * Set the {@link Component} to repaint when a row is removed.
	 *
	 * @param container
	 *            the component containing this table
	 */
	public void setContainer(Component container) {

		this.container = container;
	}

	public SourceRow get(int i) {

		return sources.get(i);
	}

	@Override
	public String getColumnName(int col) {

		return columnNames[col];
	}

	@Override
	public int getColumnCount() {

		return columnNames.length;
	}

	@Override
	public int getRowCount() {

		return sources.size();
	}

	@Override
	public Object getValueAt(int r, int c) {

		if (c == removeColIdx)
			return rmRowButtons.get(r);
		else
			return sources.get(r).get(c);
	}

	@Override
	public Class<?> getColumnClass(int col) {

		if (col == movingColIdx)
			return Boolean.class;
		else if (col == removeColIdx)
			return JButton.class;
		else
			return String.class;
	}

	@Override
	public boolean isCellEditable(int row, int col) {

		return true;
	}

	@Override
	public void setValueAt(Object value, int row, int col) {

		if (col == movingColIdx)
			sources.get(row).moving = (Boolean)value;
		else if (col == nameColIdx)
			sources.get(row).name = (String)value;
		else if (col == locationColIdx)
			sources.get(row).location = (String)value;
		else if (col == transformColIdx)
			setTransform(row, (String)value);
	}

	public N5Metadata getMetadata(int row) {

		return metadataList.get(row);
	}

	public void setTransform(final int row, final String value) {

		if (transformChangedCallback != null) {
			final String res = transformChangedCallback.apply(value);
			if (res != null)
				sources.get(row).transformUrl = res;
			else
				sources.get(row).transformUrl = value;
		} else
			sources.get(row).transformUrl = value;
	}

	/**
	 * Adds a row with the default name for its location (see {@link #defaultName}).
	 *
	 * @param location the source's location: a url, an ImagePlus title, or a Dataset's source
	 * @param moving whether the source is moving
	 * @param type the kind of location
	 * @param metadata the source's metadata, may be null
	 */
	public void add(String location, boolean moving, SourceType type, N5Metadata metadata)
	{
		add(defaultName(location, type, metadata), location, moving, type, metadata);
	}

	public void add(String name, String location, boolean moving, SourceType type, N5Metadata metadata)
	{
		final RemoveRowButton rmButton = new RemoveRowButton(sources.size());
		rmRowButtons.add(rmButton);
		sources.add(new SourceRow(name, location, moving, "", type));
		metadataList.add(metadata);
	}

	public void add(String srcName, boolean moving, SourceType type) {

		add(srcName, moving, type, null);
	}

	public void add(String srcName, boolean moving) {

		add(srcName, moving, SourceType.URL);
	}

	public void add(String srcName) {

		add(srcName, false);
	}

	public void add(String srcName, N5Metadata meta) {

		add(srcName, false, SourceType.URL, meta);
	}

	public void addImagePlus(String srcName) {

		addImagePlus(srcName, false);
	}

	public void addImagePlus(String srcName, boolean isMoving) {

		add(srcName, isMoving, SourceType.IMAGEPLUS);
	}

	public void addDataset(String srcName) {

		addImagePlus(srcName, false);
	}

	public void addDataset(String srcName, boolean isMoving) {

		add(srcName, isMoving, SourceType.DATASET);
	}

	public boolean remove(int i) {

		if (i >= sources.size())
			return false;

		sources.remove(i);
		rmRowButtons.remove(i);
		metadataList.remove(i);
		updateRmButtonIndexes();

		if (container != null)
			container.repaint();

		return true;
	}

	/**
	 * The short name a source gets when it is added, used as its source and coordinate
	 * system name.
	 * <ul>
	 * <li>an ImagePlus: its title, without the "imagej:" prefix</li>
	 * <li>a Dataset: its location</li>
	 * <li>a url: the last part of the dataset's path, or the container's file name without
	 * its storage extension when the url names the container's root</li>
	 * </ul>
	 *
	 * @param location the source's location
	 * @param type the kind of location
	 * @param metadata the source's metadata, may be null
	 * @return the default name
	 */
	public static String defaultName(final String location, final SourceType type, final N5Metadata metadata) {

		if (location == null)
			return "";

		if (type == SourceType.IMAGEPLUS)
			return location.replaceAll("^" + BigWarpInitDialog.ImageJPrefix, "");
		else if (type == SourceType.DATASET)
			return location;

		String group = metadata != null ? metadata.getPath() : null;
		String container = location;
		try {
			final N5URI n5uri = new N5URI(location.trim());
			container = n5uri.getContainerPath();
			if (group == null)
				group = n5uri.getGroupPath();
		} catch (final URISyntaxException e) {}

		final String groupName = lastPathPart(group);
		if (!groupName.isEmpty())
			return groupName;

		final String containerName = lastPathPart(container);
		for (final String ext : CONTAINER_EXTENSIONS)
			if (containerName.toLowerCase().endsWith(ext))
				return containerName.substring(0, containerName.length() - ext.length());

		return containerName;
	}

	private static String lastPathPart(final String path) {

		if (path == null)
			return "";

		final String trimmed = path.replaceAll("/+$", "");
		return trimmed.substring(trimmed.lastIndexOf('/') + 1);
	}

	private void updateRmButtonIndexes() {

		for (int i = 0; i < rmRowButtons.size(); i++)
			rmRowButtons.get(i).setRow(i);
	}

	public static class SourceRow {

		/** the short name used as the source and coordinate system name */
		public String name;
		/** a url, an ImagePlus title, or a Dataset's source */
		public String location;
		public boolean moving;
		public String transformUrl;

		public SourceType type;

		public SourceRow(String name, String location, boolean moving, String transformUrl, SourceType type) {

			this.name = name;
			this.location = location;
			this.moving = moving;
			this.transformUrl = transformUrl;
			this.type = type;
		}

		public SourceRow(String location, boolean moving, String transformName) {

			this(defaultName(location, SourceType.URL, null), location, moving, transformName, SourceType.URL);
		}

		public Object get(int c) {

			if (c == nameColIdx)
				return name;
			else if (c == locationColIdx)
				return location;
			else if (c == movingColIdx)
				return moving;
			else if (c == transformColIdx)
				return transformUrl;
			else
				return null;
		}

		public RealTransform getTransform() {

			if (transformUrl != null && !transformUrl.isEmpty()) {
				final String trimUrl = transformUrl.trim();
				try {
					final N5URI n5Uri = new N5URI(trimUrl);
					final URI uri = n5Uri.getURI();
					if (uri.getFragment() == null) {
						final String groupPath = uri.getQuery() == null ? N5DisplacementField.FORWARD_ATTR : n5Uri.getGroupPath();
						final boolean isInverse = groupPath.endsWith(N5DisplacementField.INVERSE_ATTR);
						return N5DisplacementField.open(
								new N5Factory().openReader(n5Uri.getContainerPath()),
								groupPath,
								isInverse);
					}
				} catch (final URISyntaxException e) {}

				return NgffTransformations.open(trimUrl);
			}

			return null;
		}

		public Supplier<String> getTransformUri() {

			if (transformUrl != null && !transformUrl.isEmpty())
				return () -> transformUrl;

			return null;
		}
	}

	protected static class RemoveRowButton extends JButton {

		private int row;

		public RemoveRowButton(int row) {

			super("remove");
			setRow(row);
		}

		public int getRow() {

			return row;
		}

		public void setRow(int row) {

			this.row = row;
		}
	}

	/**
	 * From
	 * http://www.java2s.com/Code/Java/Swing-Components/ButtonTableExample.htm
	 */
	protected static class ButtonRenderer extends JButton implements TableCellRenderer {

		public ButtonRenderer() {

			setOpaque(true);
		}

		@Override
		public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {

			if (isSelected) {
				setForeground(table.getSelectionForeground());
				setBackground(table.getSelectionBackground());
			} else {
				setForeground(table.getForeground());
				setBackground(UIManager.getColor("Button.background"));
			}
			setText((value == null) ? "" : ((RemoveRowButton)value).getText());
			return this;
		}
	}

	/**
	 * From
	 * http://www.java2s.com/Code/Java/Swing-Components/ButtonTableExample.htm
	 */
	protected static class ButtonEditor extends DefaultCellEditor {

		protected JButton button;

		private String label;

		private RemoveRowButton thisButton;

		private BigWarpSourceTableModel model;

		private boolean isPushed;

		public ButtonEditor(JCheckBox checkBox, BigWarpSourceTableModel model) {

			super(checkBox);
			checkBox.setText("-");
			this.model = model;

			button = new JButton();
			button.setOpaque(true);
			button.addActionListener(new ActionListener() {

				@Override
				public void actionPerformed(ActionEvent e) {

					fireEditingStopped();
				}
			});
		}

		@Override
		public Component getTableCellEditorComponent(JTable table, Object value, boolean isSelected, int row, int column) {

			if (isSelected) {
				button.setForeground(table.getSelectionForeground());
				button.setBackground(table.getSelectionBackground());
			} else {
				button.setForeground(table.getForeground());
				button.setBackground(table.getBackground());
			}
			thisButton = ((RemoveRowButton)value);
			label = (value == null) ? "" : thisButton.getText();
			button.setText(label);
			isPushed = true;
			return button;
		}

		@Override
		public Object getCellEditorValue() {

			if (isPushed) {
				model.remove(thisButton.getRow());
			}
			isPushed = false;
			return new String(label);
		}

		@Override
		public boolean stopCellEditing() {

			isPushed = false;
			return super.stopCellEditing();
		}

		@Override
		protected void fireEditingStopped() {

			super.fireEditingStopped();
		}
	}

}
