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
package bdv.ij;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.Map.Entry;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.swing.JFrame;

import org.janelia.saalfeldlab.n5.Compression;
import org.janelia.saalfeldlab.n5.GzipCompression;
import org.janelia.saalfeldlab.n5.Lz4Compression;
import org.janelia.saalfeldlab.n5.N5Writer;
import org.janelia.saalfeldlab.n5.RawCompression;
import org.janelia.saalfeldlab.n5.XzCompression;
import org.janelia.saalfeldlab.n5.blosc.BloscCompression;
import org.janelia.saalfeldlab.n5.ij.N5ScalePyramidExporter;
import org.janelia.saalfeldlab.n5.imglib2.N5DisplacementField;
import org.janelia.saalfeldlab.n5.universe.factory.N5Factory;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.OmeNgffMetadataParser;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.coordinateTransformations.TransformUtils;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.v06.transformations.CoordinateTransform;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.v06.transformations.DisplacementFieldCoordinateTransform;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.v06.transformations.InvertibleAffineCoordinateTransform;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.v06.transformations.ReferencedCoordinateTransform;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.v06.transformations.SequenceCoordinateTransform;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.v06.transformations.ThinPlateSplineCoordinateTransform;
import org.janelia.saalfeldlab.n5.universe.metadata.ome.ngff.v06.transformations.TranslationCoordinateTransform;
import org.janelia.scicomp.n5.zstandard.ZstandardCompression;

import com.google.gson.JsonObject;

import bdv.gui.ExportDisplacementFieldFrame;
import bdv.gui.ExportDisplacementFieldFrame.DTYPE;
import bdv.img.WarpedSource;
import bdv.viewer.Source;
import bigwarp.BigWarp;
import bigwarp.BigWarpData;
import bigwarp.BigWarpExporter;
import bigwarp.landmarks.LandmarkTableModel;
import bigwarp.source.SourceInfo;
import bigwarp.transforms.BigWarpTransform;
import bigwarp.transforms.NgffTransformations;
import bigwarp.transforms.SlicerTransformations;
import fiji.util.gui.GenericDialogPlus;
import ij.IJ;
import ij.ImageJ;
import ij.ImagePlus;
import ij.Macro;
import ij.WindowManager;
import ij.plugin.PlugIn;
import ij.plugin.frame.Recorder;
import jitk.spline.ThinPlateR2LogRSplineKernelTransform;
import mpicbg.models.InvertibleCoordinateTransform;
import mpicbg.models.Model;
import mpicbg.models.TranslationModel2D;
import mpicbg.models.TranslationModel3D;
import net.imglib2.Cursor;
import net.imglib2.FinalInterval;
import net.imglib2.Interval;
import net.imglib2.RandomAccessibleInterval;
import net.imglib2.RealPoint;
import net.imglib2.converter.Converters;
import net.imglib2.converter.RealFloatConverter;
import net.imglib2.img.display.imagej.ImageJFunctions;
import net.imglib2.img.imageplus.FloatImagePlus;
import net.imglib2.img.imageplus.ImagePlusImgs;
import net.imglib2.iterator.IntervalIterator;
import net.imglib2.loops.LoopBuilder;
import net.imglib2.parallel.TaskExecutors;
import net.imglib2.realtransform.AffineGet;
import net.imglib2.realtransform.AffineTransform2D;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.realtransform.DisplacementFieldTransform;
import net.imglib2.realtransform.InvertibleRealTransform;
import net.imglib2.realtransform.InvertibleRealTransformSequence;
import net.imglib2.realtransform.InvertibleWrapped2DIntermediate3D;
import net.imglib2.realtransform.RealTransform;
import net.imglib2.realtransform.ScaleAndTranslation;
import net.imglib2.realtransform.ThinplateSplineTransform;
import net.imglib2.realtransform.inverse.WrappedIterativeInvertibleRealTransform;
import net.imglib2.type.NativeType;
import net.imglib2.type.numeric.IntegerType;
import net.imglib2.type.numeric.RealType;
import net.imglib2.type.numeric.integer.ByteType;
import net.imglib2.type.numeric.integer.ShortType;
import net.imglib2.type.numeric.real.DoubleType;
import net.imglib2.type.numeric.real.FloatType;
import net.imglib2.view.IntervalView;
import net.imglib2.view.Views;
import net.imglib2.view.composite.CompositeIntervalView;
import net.imglib2.view.composite.GenericComposite;

/**
 * ImageJ plugin to convert the thin plate spline to a displacement field.
 * <p>
 * If the ignoreAffine option is true, the resulting displacement field will
 * not contain the affine part of the transformation. In this case, the total
 * transformation is the displacement field first, followed by the affine part
 * of the transformation.
 *
 *
 * @author John Bogovic &lt;bogovicj@janelia.hhmi.org&gt;
 * @author Tobias Pietzsch &lt;tobias.pietzsch@gmail.com&gt;
 * @author Stephan Saalfeld &lt;saalfelds@janelia.hhmi.org&gt;
 */
public class BigWarpToDeformationFieldPlugIn implements PlugIn
{
	public static enum INVERSE_OPTIONS { FORWARD, INVERSE, BOTH };

	public static final String[] compressionOptions = new String[]{
			N5ScalePyramidExporter.RAW_COMPRESSION,
			N5ScalePyramidExporter.GZIP_COMPRESSION,
			N5ScalePyramidExporter.LZ4_COMPRESSION,
			N5ScalePyramidExporter.XZ_COMPRESSION,
			N5ScalePyramidExporter.BLOSC_COMPRESSION,
			N5ScalePyramidExporter.ZSTD_COMPRESSION
			};

	public static final String flattenOption = "Flat";
	public static final String sequenceOption = "Sequence";

	public static void main( final String[] args )
	{
		new ImageJ();

		new Recorder();
		Recorder.record = true;

//		IJ.run("Boats (356K)");
//		ImagePlus imp = IJ.openImage( "/groups/saalfeld/home/bogovicj/tmp/mri-stack.tif" );
		final ImagePlus imp = IJ.openImage( "/home/john/tmp/mri-stack.tif" );
//		ImagePlus imp = IJ.openImage( "/home/john/tmp/mri-stack_mm.tif" );
		imp.show();

		new BigWarpToDeformationFieldPlugIn().run( null );
	}

	public <T> void runFromBigWarpInstance( final BigWarp<?> bw )
	{
		ExportDisplacementFieldFrame.createAndShow( bw );
	}

	public static void runFromParameters( final DeformationFieldExportParameters params, final BigWarpData<?> data, final LandmarkTableModel landmarkModel, final BigWarpTransform bwTransform )
	{
		final String unit = "pixel";
		LandmarkTableModel ltm;

		if( landmarkModel == null )
		{
			if( params.landmarkPath == null || params.landmarkPath.isEmpty() )
			{
				IJ.showMessage( "Must provide landmark file." ); // TODO message differently
				return;
			}

			// load landmarks
			try
			{
				ltm = LandmarkTableModel.loadFromCsv( new File( params.landmarkPath ), false );
			}
			catch ( final IOException e )
			{
				e.printStackTrace();
				return;
			}
		}
		else
			ltm = landmarkModel;

		final int ndims = ltm.getNumdims();
		double[] spacing = new double[ ndims ];
		double[] offset = new double[ ndims ];
		long[] dims = new long[ ndims ];
		if ( params.spacing != null )

			spacing = params.spacing;

		if ( params.offset != null )
			offset = params.offset;

		if ( params.size != null )
			dims = params.size;

		ImagePlus imp = null;
		if ( params.n5Base.isEmpty() )
		{
			if( !bwTransform.isNonlinear() ) // is linear
			{
				IJ.showMessage("unsupported at the moment");
			}
			else if ( params.inverseOption.equals( INVERSE_OPTIONS.BOTH.toString() ) )
			{
				imp = toImagePlus( data, ltm, bwTransform, params.ignoreAffine, params.flatten(), false, params.virtual, params.size, params.spacing, params.nThreads );
				imp = toImagePlus( data, ltm, bwTransform, params.ignoreAffine, params.flatten(), true, params.virtual, params.size, params.spacing, params.nThreads );
			}
			else
			{
				final boolean inverse = params.inverseOption.equals( INVERSE_OPTIONS.INVERSE.toString() );
				imp = toImagePlus( data, ltm, bwTransform, params.ignoreAffine, params.flatten(), inverse, params.virtual, params.size, params.spacing, params.nThreads );
			}
			if( imp != null )
				imp.show();
		}
		else
		{
			if( !bwTransform.isNonlinear() ) // is linear
			{
				writeAffineN5(params.n5Base, params.n5Dataset, params.inverseOption, data, bwTransform, params.createScene);
			}
			else if ( params.format.equals(ExportDisplacementFieldFrame.FMT_BIGWARP_TPS))
			{
				writeTpsN5(params.n5Base, params.n5Dataset, data, bwTransform, params.createScene );
			}
			else if ( params.inverseOption.equals( INVERSE_OPTIONS.BOTH.toString() ) )
			{
				writeN5( params.n5Base, params.n5Dataset + "/dfield", ltm, bwTransform, data, dims, spacing, offset, unit, params.blockSize, params.compression, params.nThreads, params.format, params.ignoreAffine, params.flatten(),
						params.dataType, params.maxQuantizationError, false, params.inverseTolerance, params.inverseMaxIterations, params.createScene);
				writeN5( params.n5Base, params.n5Dataset + "/invdfield", ltm, bwTransform, data, dims, spacing, offset, unit, params.blockSize, params.compression, params.nThreads, params.format, params.ignoreAffine, params.flatten(),
						params.dataType, params.maxQuantizationError, true, params.inverseTolerance, params.inverseMaxIterations, params.createScene);
			}
			else
			{
				final boolean inverse = params.inverseOption.equals( INVERSE_OPTIONS.INVERSE.toString() );
				writeN5( params.n5Base, params.n5Dataset, ltm, bwTransform, data, dims, spacing, offset, unit, params.blockSize, params.compression, params.nThreads, params.format, params.ignoreAffine, params.flatten(),
						params.dataType, params.maxQuantizationError, inverse, params.inverseTolerance, params.inverseMaxIterations, params.createScene);
			}
		}
	}

	@Override
	public void run( final String args )
	{
		if ( IJ.versionLessThan( "1.40" ) )
			return;

		final String macroOptions = Macro.getOptions();
		String options = args;
		if( options == null || options.isEmpty())
			options = macroOptions;

		final boolean isMacro = (options != null && !options.isEmpty());

		if( isMacro )
			ExportDisplacementFieldFrame.runMacro( macroOptions );
		else
			ExportDisplacementFieldFrame.createAndShow();
	}

	public static ImagePlus toImagePlus(
			final BigWarpData<?> data,
			final LandmarkTableModel ltm,
			final BigWarpTransform bwTransform,
			final boolean splitAffine,
			final boolean flatten,
			final boolean inverse,
			final boolean virtual,
			final long[] dims,
			final double[] spacing,
			final int nThreads )
	{
		final double[] offset = new double[ spacing.length ];
		return toImagePlus( data, ltm, bwTransform, splitAffine, flatten, inverse, virtual, dims, spacing, offset, nThreads );
	}

	/**
	 *
	 * @param data the {@link BigWarpData}
	 * @param ltm the {@link LandmarkTableModel}
	 * @param bwTransform the {@link BigWarpTransform}
	 * @param splitAffine omit the affine part of the transformation
	 * @param flatten include any fixed transformation
	 * @param inverse output the inverse transformation
	 * @param virtual output of virtual image
	 * @param dims the dimensions of the output {@link ImagePlus}'s spatial dimensions
	 * @param spacing the pixel spacing of the output field
	 * @param offset the physical offset (origin) of the output field
	 * @param nThreads number of threads for copying
	 * @return the image plus representing the displacement field
	 */
	public static ImagePlus toImagePlus(
			final BigWarpData<?> data,
			final LandmarkTableModel ltm,
			final BigWarpTransform bwTransform,
			final boolean splitAffine,
			final boolean flatten,
			final boolean inverse,
			final boolean virtual,
			final long[] dims,
			final double[] spacing,
			final double[] offset,
			final int nThreads )
	{
		BigWarpTransform bwXfm;
		if( bwTransform == null )
			bwXfm = new BigWarpTransform( ltm, BigWarpTransform.TPS );
		else
			bwXfm = bwTransform;

		final InvertibleRealTransform fwdTransform = getTransformation( data, bwXfm, flatten, splitAffine );
		final InvertibleRealTransform startingTransform = inverse ? fwdTransform.inverse() : fwdTransform;

		final InvertibleRealTransform transform;
		final int nd = ltm.getNumdims();
		long[] ipDims = null;
		if ( nd == 2 )
		{
			ipDims = new long[ 4 ];
			ipDims[ 0 ] = dims[ 0 ];
			ipDims[ 1 ] = dims[ 1 ];
			ipDims[ 2 ] = 2;
			ipDims[ 3 ] = 1;

			if (bwXfm.isMasked())
				transform = new InvertibleWrapped2DIntermediate3D(startingTransform);
			else
				transform = startingTransform;
		}
		else if ( nd == 3 )
		{
			ipDims = new long[ 4 ];
			ipDims[ 0 ] = dims[ 0 ];
			ipDims[ 1 ] = dims[ 1 ];
			ipDims[ 2 ] = 3;
			ipDims[ 3 ] = dims[ 2 ];

			transform = startingTransform;
		}
		else
			return null;

		final RandomAccessibleInterval< DoubleType > dfieldVirt = DisplacementFieldTransform.createDisplacementField( transform, new FinalInterval( dims ), spacing, offset );

		ImagePlus dfieldIp;
		if( virtual )
		{
			final RealFloatConverter<DoubleType> conv = new RealFloatConverter<>();
			final RandomAccessibleInterval< FloatType > dfieldF = Views.moveAxis(
						Converters.convert2( dfieldVirt, conv, FloatType::new ),
						0, 2 );
			dfieldIp = ImageJFunctions.wrap( dfieldF, "" ); // title gets set below
		}
		else
		{
			final FloatImagePlus< FloatType > dfield = ImagePlusImgs.floats( ipDims );

			// make the "vector" axis the first dimension
			// 2d displacement fields will have an extraneous singleton z-dimension
			final RandomAccessibleInterval< FloatType > dfieldImpPerm = Views.dropSingletonDimensions( Views.moveAxis( dfield, 2, 0 ));
			LoopBuilder.setImages( dfieldVirt, dfieldImpPerm ).multiThreaded( TaskExecutors.fixedThreadPool( nThreads ) ).forEachPixel( (x,y) -> { y.setReal(x.get()); });
			dfieldIp = dfield.getImagePlus();
		}

		String title = "bigwarp dfield";
		if ( splitAffine )
			title += " (no affine)";

		dfieldIp.setTitle( title );

		dfieldIp.getCalibration().pixelWidth = spacing[ 0 ];
		dfieldIp.getCalibration().pixelHeight = spacing[ 1 ];

		dfieldIp.getCalibration().xOrigin = offset[ 0 ];
		dfieldIp.getCalibration().yOrigin = offset[ 1 ];

		if( spacing.length > 2 )
		{
			dfieldIp.getCalibration().pixelDepth = spacing[ 2 ];
			dfieldIp.getCalibration().zOrigin = offset[ 2 ];
		}

		return dfieldIp;
	}

	/**
	 * Returns the transformation to be converted to a displacement field.
	 *
	 * @param data the bigwarp data storing the fixed transformations
	 * @param transform the current transformation
	 * @param concatPreTransforms concatenate the current with fixed transformation
	 * @param ignoreAffine whether the output should include the affine part of the transformation
	 * @return the transformation
	 */
	public static InvertibleRealTransform getTransformation( final BigWarpData<?> data, final BigWarpTransform transform, final boolean concatPreTransforms,
			final boolean ignoreAffine )
	{
		final InvertibleRealTransform tps = transform.getTransformation( false );

		AffineGet affine = null;
		if( ignoreAffine )
			affine = transform.affinePartOfTps();

		if ( !ignoreAffine && ( data == null || !concatPreTransforms ) )
		{
			return tps;
		}

		InvertibleRealTransform preTransform = null;
		if( data != null && concatPreTransforms )
		{
			for ( final Entry< Integer, SourceInfo > entry : data.sourceInfos.entrySet() )
			{
				if ( entry.getValue().getTransform() != null )
				{
					final RealTransform tform = entry.getValue().getTransform();
					if( tform instanceof InvertibleRealTransform )
					{
						preTransform = ( InvertibleRealTransform ) tform;
					}
					else
					{
						final WrappedIterativeInvertibleRealTransform< RealTransform > ixfm = new WrappedIterativeInvertibleRealTransform<>( tform );
						// use same parameters as the passed transform, hopefully that works
						// alternatively, I could wrap the sequence in the iterative invertible transform - there are tradeoffs here
						// TODO consider the tradeoffs
						ixfm.getOptimzer().setMaxIters( transform.getInverseMaxIterations() );
						ixfm.getOptimzer().setTolerance( transform.getInverseTolerance() );
						preTransform = ixfm;
					}
					break;
				}
			}
		}

		final InvertibleRealTransform startingTransform;
		if ( preTransform != null || affine != null )
		{
			final InvertibleRealTransformSequence seq = new InvertibleRealTransformSequence();
			seq.add( tps );

			if( affine != null )
				seq.add( affine.inverse() );

			if( preTransform != null )
				seq.add( preTransform );

			startingTransform = seq;
		}
		else
			startingTransform = tps;

		return startingTransform;
	}

	public static void writeTpsN5(
			final String n5BasePath,
			final String n5Dataset,
			final BigWarpData<?> data,
			final BigWarpTransform bwTransform) {

		writeTpsN5(n5BasePath, n5Dataset, data, bwTransform, false);
	}

	public static void writeTpsN5(
			final String n5BasePath,
			final String n5Dataset,
			final BigWarpData<?> data,
			final BigWarpTransform bwTransform,
			final boolean createScene) {

		if (!bwTransform.getTransformType().equals(BigWarpTransform.TPS)) {
			System.err.println(String.format("Can not write tranform type (%s) as Bigwarp Thin-plate-spline",
					bwTransform.getTransformType()));
			return;
		}

		final String mvgSpaceName = data != null && data.numMovingSources() > 0 ? data.getMovingSource( 0 ).getSpimSource().getName() : "moving";
		final String tgtSpaceName = data != null  && data.numTargetSources() > 0 ? data.getTargetSource( 0 ).getSpimSource().getName() : "target";

		// the TPS is an "inverse" transform from target space to moving space
		final String input = tgtSpaceName;
		final String output = mvgSpaceName;
		final String name = input + " to " + output;

		final String dataset = (n5Dataset == null) ? "" : n5Dataset;
		final N5Factory factory = new N5Factory()
				.options(opts -> opts.gsonBuilder(NgffTransformations.gsonBuilder()));
		final N5Writer n5 = factory.openWriter( n5BasePath );

		final ThinPlateSplineCoordinateTransform ct = ThinPlateSplineCoordinateTransform.options()
				.name(name).input(input).output(output)
				.transform(bwTransform.getTpsBase())
				.build();
		NgffTransformations.addCoordinateTransformations(n5, dataset, ct);

		// also add reference to root
		NgffTransformations.addCoordinateTransformations(n5, "", ct);

		if (createScene) {
			// the TPS maps target to moving, and the moving source's fixed transform comes after it
			final String refUri = movingTransformUri(data);
			final CoordinateTransform<?> sceneCt = refUri == null ? ct
					: SequenceCoordinateTransform.options()
							.name(name).input(ct.getInput()).output(ct.getOutput())
							.transformations(ct, new ReferencedCoordinateTransform(refUri))
							.build();
			writeScene(n5, n5BasePath, data, sceneCt, true);
		}

		n5.close();
	}

	public static void writeAffineN5(
			final String n5BasePath,
			final String n5Dataset,
			final BigWarpData<?> data,
			final BigWarpTransform bwTransform) {

		writeAffineN5(n5BasePath, n5Dataset, INVERSE_OPTIONS.FORWARD.toString(), data, bwTransform);
	}

	public static void writeAffineN5(
			final String n5BasePath,
			final String n5Dataset,
			final String inverseOption,
			final BigWarpData<?> data,
			final BigWarpTransform bwTransform )
	{
		writeAffineN5(n5BasePath, n5Dataset, inverseOption, data, bwTransform, false);
	}

	public static void writeAffineN5(
			final String n5BasePath,
			final String n5Dataset,
			final String inverseOption,
			final BigWarpData<?> data,
			final BigWarpTransform bwTransform,
			final boolean createScene )
	{
		final String mvgSpaceName = data != null && data.numMovingSources() > 0 ? data.getMovingSource( 0 ).getSpimSource().getName() : "moving";
		final String tgtSpaceName = data != null  && data.numTargetSources() > 0 ? data.getTargetSource( 0 ).getSpimSource().getName() : "target";

		final boolean isInverse = inverseOption.equals(INVERSE_OPTIONS.INVERSE.toString());
		final String input = isInverse ? tgtSpaceName : mvgSpaceName;
		final String output = isInverse ? mvgSpaceName : tgtSpaceName;
		final String name = input + " to " + output;

		final InvertibleCoordinateTransform tform = isInverse ? bwTransform.getCoordinateTransform().createInverse()
				: bwTransform.getCoordinateTransform();

		final CoordinateTransform<?> ct = buildLinearCoordinateTransformation(tform, name, input, output, bwTransform);
		if (ct == null)
			return;

		final String dataset = (n5Dataset == null) ? "" : n5Dataset;
		final N5Factory factory = new N5Factory()
				.options(opts -> opts.gsonBuilder(NgffTransformations.gsonBuilder()));
		final N5Writer n5 = factory.openWriter(n5BasePath);
		NgffTransformations.addCoordinateTransformations(n5, dataset, ct);

		if (createScene) {
			// the forward direction maps target to moving (see buildLinearCoordinateTransformation),
			// and the fixed transform of the moving source comes after it
			final String refUri = movingTransformUri(data);
			if (refUri == null)
				writeScene(n5, n5BasePath, data, ct, !isInverse);
			else if (!isInverse)
				writeScene(n5, n5BasePath, data, SequenceCoordinateTransform.options()
						.name(ct.getName()).input(ct.getInput()).output(ct.getOutput())
						.transformations(ct, new ReferencedCoordinateTransform(refUri))
						.build(), true);
			else // a reference can not be inverted
				IJ.log("NGFF scene not written: the moving source has a fixed transform, which can only be included in the target to moving direction");
		}
		n5.close();

		// TODO: should the transform also be added to the root of the container?
	}

	protected static CoordinateTransform<?> buildLinearCoordinateTransformation(
			final InvertibleCoordinateTransform tform,
			final String name, final String input, final String output,
			final BigWarpTransform bwTransform) {

		CoordinateTransform<?> ct = null;
		switch( bwTransform.getTransformType()) {
		case BigWarpTransform.TRANSLATION:
			if (tform instanceof TranslationModel2D)
				ct = TranslationCoordinateTransform.options()
						.name(name).input(output).output(input)
						.translation(((TranslationModel2D)tform).getTranslation())
						.build();
			else if (tform instanceof TranslationModel3D)
				ct = TranslationCoordinateTransform.options()
						.name(name).input(output).output(input)
						.translation(((TranslationModel3D)tform).getTranslation())
						.build();
			break;
		case BigWarpTransform.SIMILARITY:
		case BigWarpTransform.ROTATION:
		case BigWarpTransform.AFFINE:
			final double[][] simparams = TransformUtils.affineToMatrix(bwTransform.toImglib2((Model<?>)tform));
			ct = InvertibleAffineCoordinateTransform.options()
					.name(name).input(output).output(input)
					.affine(simparams)
					.build();
			break;
		}

		return ct;
	}

	public static void writeN5(
			final String n5BasePath,
			final LandmarkTableModel ltm,
			final BigWarpTransform bwTransform,
			final BigWarpData<?> data,
			final long[] dims,
			final double[] spacing,
			final double[] offset,
			final String unit,
			final int[] spatialBlockSize,
			final Compression compression,
			final int nThreads,
			final String format,
			final boolean flatten,
			final boolean inverse,
			final double invTolerance,
			final int invMaxIters) throws IOException {

		writeN5(n5BasePath, N5DisplacementField.FORWARD_ATTR, ltm, bwTransform, data, dims, spacing, offset, unit, spatialBlockSize, compression, nThreads, format,
				flatten, DTYPE.FLOAT, 0.01, inverse, invTolerance, invMaxIters);
	}

	public static <T extends NativeType<T> & RealType<T>, Q extends NativeType<Q> & IntegerType<Q>> void writeN5(
			final String n5BasePath,
			final String n5Dataset,
			final LandmarkTableModel ltm,
			final BigWarpTransform bwTransform,
			final BigWarpData<?> data,
			final long[] dims,
			final double[] spacing,
			final double[] offset,
			final String unit,
			final int[] spatialBlockSize,
			final Compression compression,
			final int nThreads,
			final String format,
			final boolean flatten,
			final DTYPE dtype,
			final double maxError,
			final boolean inverse,
			final double invTolerance,
			final int invMaxIters) throws IOException {

		writeN5(n5BasePath, n5Dataset, ltm, bwTransform, data, dims, spacing, offset, unit, spatialBlockSize, compression, nThreads, format, false,
				flatten, dtype, maxError, inverse, invTolerance, invMaxIters);
	}

	public static <T extends NativeType<T> & RealType<T>, Q extends NativeType<Q> & IntegerType<Q>> void writeN5(
			final String n5BasePath,
			final String n5Dataset,
			final LandmarkTableModel ltm,
			final BigWarpTransform bwTransform,
			final BigWarpData<?> data,
			final long[] dims,
			final double[] spacing,
			final double[] offset,
			final String unit,
			final int[] spatialBlockSizeArg,
			final Compression compression,
			final int nThreads,
			final String format,
			final boolean splitAffine,
			final boolean flatten,
			final DTYPE dtype,
			final double maxError,
			final boolean inverse,
			final double invTolerance,
			final int invMaxIters) {

		writeN5(n5BasePath, n5Dataset, ltm, bwTransform, data, dims, spacing, offset, unit, spatialBlockSizeArg, compression, nThreads, format, splitAffine,
				flatten, dtype, maxError, inverse, invTolerance, invMaxIters, false);
	}

	@SuppressWarnings("rawtypes")
	public static <T extends NativeType<T> & RealType<T>, Q extends NativeType<Q> & IntegerType<Q>> void writeN5(
			final String n5BasePath,
			final String n5Dataset,
			final LandmarkTableModel ltm,
			final BigWarpTransform bwTransform,
			final BigWarpData<?> data,
			final long[] dims,
			final double[] spacing,
			final double[] offset,
			final String unit,
			final int[] spatialBlockSizeArg,
			final Compression compression,
			final int nThreads,
			final String format,
			final boolean splitAffine,
			final boolean flatten,
			final DTYPE dtype,
			final double maxError,
			final boolean inverse,
			final double invTolerance,
			final int invMaxIters,
			final boolean createScene) {

		final String dataset = (n5Dataset == null || n5Dataset.isEmpty()) ? N5DisplacementField.FORWARD_ATTR : n5Dataset;

		final String mvgSpaceName = getMovingName(data);
		final String tgtSpaceName = getTargetName(data);
		final String inputSpace;
		final String outputSpace;
		if( inverse )
		{
			inputSpace = mvgSpaceName;
			outputSpace = tgtSpaceName;
		}
		else
		{
			inputSpace = tgtSpaceName;
			outputSpace = mvgSpaceName;
		}

		final BigWarpTransform bwXfm;
		if( bwTransform == null )
			bwXfm = new BigWarpTransform( ltm, BigWarpTransform.TPS );
		else
			bwXfm = bwTransform;

		bwXfm.setInverseMaxIterations( invMaxIters );
		bwXfm.setInverseTolerance( invTolerance );

		final InvertibleRealTransform fwdTransform = getTransformation( data, bwXfm, flatten, splitAffine );
		final InvertibleRealTransform totalTransform = inverse ? fwdTransform.inverse() : fwdTransform;
		final InvertibleRealTransform transform;

		if (totalTransform.numSourceDimensions() == 2 && bwXfm.isMasked())
			transform = new InvertibleWrapped2DIntermediate3D(totalTransform);
		else
			transform = totalTransform;

		final int[] spatialBlockSize = fillBlockSize( spatialBlockSizeArg, ltm.getNumdims() );
		final int[] blockSize = new int[ spatialBlockSize.length + 1 ];
		blockSize[ 0 ] = spatialBlockSize.length;
		System.arraycopy( spatialBlockSize, 0, blockSize, 1, spatialBlockSize.length );

		final N5Factory factory = new N5Factory()
				.options(opts -> opts.gsonBuilder(NgffTransformations.gsonBuilder()));
		final N5Writer n5 = factory.openWriter( n5BasePath );


		// TODO generalize
		// get first transformUri for a moving source
		ReferencedCoordinateTransform<?> refCt = null;
		if( !flatten )
		{
			for ( final Entry<Integer, SourceInfo> e : data.sourceInfos.entrySet() )
			{
				final SourceInfo i = e.getValue();
				if( i.isMoving() &&  i.getTransformUri() != null && !i.getTransformUri().isEmpty())
				{
					refCt = new ReferencedCoordinateTransform( i.getTransformUri() );
					break;
				}
			}
		}


		// ngff stores a quantized field through a dataset codec: the array's own type
		// stays real-valued and the codec narrows it, so the field is built as float
		// rather than at the stored integral type. Every other format quantizes the
		// values themselves, and builds the field at the type it was asked for.
		final boolean isNgff = !format.equals(ExportDisplacementFieldFrame.FMT_SLICER)
				&& !format.equals(ExportDisplacementFieldFrame.FMT_N5);
		final DTYPE fieldDtype = (isNgff && isQuantized(dtype)) ? DTYPE.FLOAT : dtype;

		final RandomAccessibleInterval<T> dfield;
		if (splitAffine) {

			// the affine part
			final AffineGet affine = bwXfm.affinePartOfTps();
			final InvertibleAffineCoordinateTransform ngffAffine = new InvertibleAffineCoordinateTransform(TransformUtils.affineToMatrix(affine));

			dfield = buildDisplacementField(fieldDtype, transform, new FinalInterval(dims), spacing, offset);
			if (format.equals(ExportDisplacementFieldFrame.FMT_SLICER)) {
				final ThreadPoolExecutor exec = new ThreadPoolExecutor(nThreads, nThreads, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>());
				SlicerTransformations.saveDisplacementField(n5, dataset, dfield, blockSize, compression, exec);
				awaitShutdown(exec); // N5Utils.save(...exec) returns before the block writes finish; join before continuing
				SlicerTransformations.saveAffine(n5, dataset, affine);
			} else if (format.equals(ExportDisplacementFieldFrame.FMT_N5)) {
				// TODO Implement me

				// affine parameter may be null
				final Q q = getQuantizedDataType(dtype);
				if (q == null) // no quantization
					N5DisplacementField.save(n5, dataset, affine, dfield,
							spacing, offset, blockSize, compression);
				else
					N5DisplacementField.save(n5, dataset, affine, dfield,
							spacing, offset, blockSize, compression,
							q, maxError);

			} else {
				final DisplacementFieldCoordinateTransform<?> dfieldTform = NgffTransformations.save(n5, dataset, dfield, inputSpace, outputSpace, spacing, offset,
						unit, blockSize, compression, dtype, maxError, nThreads);

				// the transform sequence needs to have a reference to whatever transform was imported, if requested
				final CoordinateTransform[] ctList = refCt == null ? new CoordinateTransform[]{dfieldTform, ngffAffine}
						: new CoordinateTransform[]{dfieldTform, ngffAffine, refCt};

				// the total transform
				final SequenceCoordinateTransform totalTform = SequenceCoordinateTransform.options()
						.name("").input(inputSpace).output(outputSpace)
						.transformations(ctList)
						.build();

				NgffTransformations.addCoordinateTransformations(n5, "/", totalTform);

				if (createScene)
					writeSceneField(n5, n5BasePath, data, totalTform, inverse, refCt);
			}
		}
		else {

			dfield = buildDisplacementField(fieldDtype, transform, new FinalInterval(dims), spacing, offset);

			if (format.equals(ExportDisplacementFieldFrame.FMT_SLICER)) {
				final ThreadPoolExecutor exec = new ThreadPoolExecutor(nThreads, nThreads, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>());
				SlicerTransformations.saveDisplacementField(n5, dataset, dfield, blockSize, compression, exec);
				awaitShutdown(exec); // N5Utils.save(...exec) returns before the block writes finish; join before continuing

				// for slicer, this affine represents the pixel to physical transformation
				SlicerTransformations.saveAffine(n5, dataset, new ScaleAndTranslation(spacing, offset));
			} else if (format.equals(ExportDisplacementFieldFrame.FMT_N5)) {
				// affine parameter may be null
				final Q q = getQuantizedDataType(dtype);
				if (q == null) // no quantization
					N5DisplacementField.save(n5, dataset, null, dfield,
							spacing, offset, blockSize, compression);
				else
					N5DisplacementField.save(n5, dataset, null, dfield,
							spacing, offset, blockSize, compression,
							q, maxError);

			} else {

				final DisplacementFieldCoordinateTransform<?> dfieldTform = NgffTransformations.save(
						n5, dataset, dfield, inputSpace, outputSpace, spacing, offset, unit, blockSize, compression, dtype, maxError, nThreads);

				final CoordinateTransform<?> ngffTform;
				if (refCt == null)
					ngffTform = dfieldTform;
				else
					ngffTform = SequenceCoordinateTransform.options()
							.input(refCt.getInput()).output(dfieldTform.getOutput())
							.transformations(dfieldTform, refCt)
							.build();

				NgffTransformations.addCoordinateTransformations(n5, "/", ngffTform);

				if (createScene)
					writeSceneField(n5, n5BasePath, data, ngffTform, inverse, refCt);
			}
		}

		n5.close();
	}

	/**
	 * @param data the data
	 * @return the transform uri of the first moving source that has one, or null
	 */
	private static String movingTransformUri(final BigWarpData<?> data) {

		if (data == null)
			return null;

		final SourceInfo mvg = firstSourceInfo(data, true);
		if (mvg != null && mvg.getTransformUri() != null && !mvg.getTransformUri().isEmpty())
			return mvg.getTransformUri();

		return null;
	}

	// not getSourceInfo(sac), which compares by identity and fails after a source is wrapped
	private static SourceInfo firstSourceInfo(final BigWarpData<?> data, final boolean moving) {

		for (final Entry<Integer, SourceInfo> e : data.sourceInfos.entrySet()) {
			if (e.getValue().isMoving() == moving)
				return e.getValue();
		}
		return null;
	}

	/**
	 * Writes a field transform to the scene. A fixed transform of the moving source is
	 * appended after the field, so the transform can only be written in the target to moving direction.
	 */
	private static void writeSceneField(final N5Writer n5, final String n5BasePath, final BigWarpData<?> data,
			final CoordinateTransform<?> ct, final boolean inverse, final ReferencedCoordinateTransform<?> refCt) {

		if (inverse && refCt != null) {
			IJ.log("NGFF scene not written: the moving source has a fixed transform, which can only be included in the target to moving direction");
			return;
		}
		writeScene(n5, n5BasePath, data, ct, !inverse);
	}

	/**
	 * Adds the transform to the scene at the root of the container, referencing the moving and target sources.
	 * Logs a message and writes nothing if the sources can not be referenced.
	 *
	 * @param inputIsTarget true if the transform's input is the target
	 */
	private static void writeScene(final N5Writer n5, final String n5BasePath, final BigWarpData<?> data,
			final CoordinateTransform<?> ct, final boolean inputIsTarget) {

		final SourceInfo mvg = data == null ? null : firstSourceInfo(data, true);
		final SourceInfo tgt = data == null ? null : firstSourceInfo(data, false);

		final String refusal = NgffTransformations.sceneRefusal(mvg, tgt);
		if (refusal != null) {
			IJ.log(refusal);
			return;
		}

		final JsonObject mvgRef = NgffTransformations.sceneReference(mvg, n5BasePath, "/");
		final JsonObject tgtRef = NgffTransformations.sceneReference(tgt, n5BasePath, "/");
		final JsonObject input = inputIsTarget ? tgtRef : mvgRef;
		final JsonObject output = inputIsTarget ? mvgRef : tgtRef;

		NgffTransformations.addScene(n5, "/",
				NgffTransformations.sceneTransform(ct, input, output, OmeNgffMetadataParser.storesDimensionsReversed(n5)));
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static <T extends NativeType<T> & RealType<T>> RandomAccessibleInterval<T> buildDisplacementField(DTYPE dtype,
			RealTransform transform, Interval interval, double[] spacing, double[] offset) {

		if (DTYPE.FLOAT.equals(dtype))
			return (RandomAccessibleInterval)buildDisplacementFieldFloat(transform, interval, spacing, offset);
		else
			return (RandomAccessibleInterval)buildDisplacementFieldDouble(transform, interval, spacing, offset);
	}

	private static RandomAccessibleInterval<DoubleType> buildDisplacementFieldDouble(
			RealTransform transform, Interval interval, double[] spacing, double[] offset) {

		return DisplacementFieldTransform.createDisplacementField(transform, interval, spacing, offset,
				() -> DoubleType.createVector(transform.numTargetDimensions()));
	}

	private static RandomAccessibleInterval<FloatType> buildDisplacementFieldFloat(
			RealTransform transform, Interval interval, double[] spacing, double[] offset) {

		return DisplacementFieldTransform.createDisplacementField(transform, interval, spacing, offset,
				() -> FloatType.createVector(transform.numTargetDimensions()));
	}

	private static boolean isQuantized(final DTYPE dtype) {

		return DTYPE.BYTE.equals(dtype) || DTYPE.SHORT.equals(dtype);
	}

	@SuppressWarnings("unchecked")
	private static <Q extends NativeType<Q>> Q getQuantizedDataType(DTYPE dtype) {

		switch (dtype) {
		case BYTE:
			return (Q)new ByteType();
		case SHORT:
			return (Q)new ShortType();
		default:
			return null;
		}
	}

	private static String getMovingName( final BigWarpData data ) {
		if( data != null &&  data.numMovingSources() > 0 )
		{
			final Source src = data.getMovingSource( 0 ).getSpimSource();
			if( src instanceof WarpedSource )
				return ((WarpedSource)src).getOriginalName();
			else
				return src.getName();
		}
		return "moving";
	}

	private static String getTargetName( final BigWarpData data ) {
		if( data != null &&  data.numTargetSources() > 0 )
		{
			final Source src = data.getTargetSource( 0 ).getSpimSource();
			if( src instanceof WarpedSource )
				return ((WarpedSource)src).getOriginalName();
			else
				return src.getName();
		}
		return "target";
	}

	private static int[] fillBlockSize(final int[] blockSize, final int N)
	{
		if( blockSize.length >= N )
			return blockSize;
		else
		{
			final int[] out = new int[ N ];
			final int j = blockSize.length - 1;
			for ( int i = 0; i < N; i++ )
			{
				if ( i < blockSize.length )
					out[ i ] = blockSize[ i ];
				else
					out[ i ] = blockSize[ j ];
			}
			return out;
		}
	}

	/**
	 * Shuts down {@code exec} and blocks until all its tasks complete. Necessary
	 * because {@code N5Utils.save( ..., ExecutorService )} returns before its
	 * submitted block-write tasks finish; without joining, the field array is read
	 * / the container closed while blocks are still being written, so blocks are
	 * lost (read back as zeros). See {@code bigwarp.dfield.N5UtilsExecutorSaveTest}.
	 */
	private static void awaitShutdown( final ExecutorService exec )
	{
		exec.shutdown();
		try
		{
			exec.awaitTermination( Long.MAX_VALUE, TimeUnit.MILLISECONDS );
		}
		catch ( final InterruptedException e )
		{
			Thread.currentThread().interrupt();
			throw new RuntimeException( "Interrupted while writing displacement field", e );
		}
	}

	private static RealTransform getTpsAffineToggle( final BigWarpTransform bwXfm, final boolean splitAffine )
	{
		if ( splitAffine )
		{
			final ThinPlateR2LogRSplineKernelTransform tps = bwXfm.getTpsBase();
			return new ThinplateSplineTransform(
					new ThinPlateR2LogRSplineKernelTransform( tps.getSourceLandmarks(), null, null, tps.getKnotWeights() ) );
		}
		else
			return bwXfm.getTransformation( false );
	}

	/**
	 * Get the affine part of a thin-plate spline transform. The affine will  be 2D (3D)
	 * if the transformation is 2D (3D).
	 *
	 * @param tps the {@link ThinPlateR2LogRSplineKernelTransform} instance
	 * @return the {@link AffineGet} instance.
	 *
	 * @deprecated Use {@link BigWarpTransform} method instead
	 */
	@Deprecated()
	public static AffineGet toAffine( final ThinPlateR2LogRSplineKernelTransform tps )
	{
		final double[] affineFlat = toFlatAffine( tps );
		if( affineFlat.length == 6 )
		{
			final AffineTransform2D affine = new AffineTransform2D();
			affine.set( affineFlat );
			return affine;
		}
		else if( affineFlat.length == 12 )
		{
			final AffineTransform3D affine = new AffineTransform3D();
			affine.set( affineFlat );
			return affine;
		}
		else
			return null;
	}

	public static double[] toFlatAffine( final ThinPlateR2LogRSplineKernelTransform tps )
	{
		// move this method somewhere more central?

		final double[][] tpsAffine = tps.getAffine();
		final double[] translation = tps.getTranslation();

		double[] affine;
		if( tps.getNumDims() == 2)
		{
			affine = new double[ 6 ];

			affine[ 0 ] = 1 + tpsAffine[ 0 ][ 0 ];
			affine[ 1 ] = tpsAffine[ 0 ][ 1 ];
			affine[ 2 ] = translation[ 0 ];

			affine[ 3 ] = tpsAffine[ 1 ][ 0 ];
			affine[ 4 ] = 1 + tpsAffine[ 1 ][ 1 ];
			affine[ 5 ] = translation[ 1 ];
		}
		else
		{
			affine = new double[ 12 ];

			affine[ 0 ] = 1 + tpsAffine[ 0 ][ 0 ];
			affine[ 1 ] = tpsAffine[ 0 ][ 1 ];
			affine[ 2 ] = tpsAffine[ 0 ][ 2 ];
			affine[ 3 ] = translation[ 0 ];

			affine[ 4 ] = tpsAffine[ 1 ][ 0 ];
			affine[ 5 ] = 1 + tpsAffine[ 1 ][ 1 ];
			affine[ 6 ] = tpsAffine[ 1 ][ 2 ];
			affine[ 7 ] = translation[ 1 ];

			affine[ 8 ] = tpsAffine[ 2 ][ 0 ];
			affine[ 9 ] = tpsAffine[ 2 ][ 1 ];
			affine[ 10 ] = 1 + tpsAffine[ 2 ][ 2 ];
			affine[ 11 ] = translation[ 2 ];
		}
		return affine;
	}

	public static long[] dimensionsFromImagePlus( final ImagePlus ref_imp )
	{
		long[] dims;
		if( ref_imp.getNSlices() < 2 )
		{
			dims = new long[ 2 ];
			dims[ 0 ] = ref_imp.getWidth();
			dims[ 1 ] = ref_imp.getHeight();
		}
		else
		{
			dims = new long[ 3 ];
			dims[ 0 ] = ref_imp.getWidth();
			dims[ 1 ] = ref_imp.getHeight();
			dims[ 2 ] = ref_imp.getNSlices();
		}
		return dims;
	}

	@Deprecated
	public static FloatImagePlus< FloatType > convertToDeformationField(
			final long[] dims,
			final RealTransform transform,
			final AffineGet pixToPhysical,
			final int nThreads)
	{
		final FloatImagePlus< FloatType > deformationField = ImagePlusImgs.floats( dims );

		RandomAccessibleInterval<FloatType> dfieldPermuted = deformationField;
		if( dims.length == 4 )
			dfieldPermuted = Views.permute( deformationField, 2, 3 );

		if( nThreads <= 1 )
			fromRealTransform( transform, pixToPhysical, dfieldPermuted );
		else
			fromRealTransform( transform, pixToPhysical, dfieldPermuted, nThreads );

		return deformationField;
	}

	public static boolean areTransformsTheSame( final RealTransform xfm1, final RealTransform xfm2, final Interval itvl, final double EPS )
	{

		final double[] pArray = new double[ 3 ];
		final double[] qArray = new double[ 3 ];
		final RealPoint p = RealPoint.wrap( pArray );
		final RealPoint q = RealPoint.wrap( qArray );

		final IntervalIterator c = new IntervalIterator( itvl );
		while ( c.hasNext() )
		{
			c.fwd();
			xfm1.apply( c, p );
			xfm2.apply( c, q );

			for( int d = 0; d < itvl.numDimensions(); d++ )
				if( Math.abs( p.getDoublePosition( d ) - q.getDoublePosition( d )) > EPS )
					return false;
		}
		return true;
	}

	/**
	 * Converts a {@link RealTransform} into a deformation field.
	 *
	 * Writes the result into the passed {@link RandomAccessibleInterval}. If
	 * the transform has N source dimensions, then the deformation field must
	 * have at least N+1 dimensions where the last dimensions of of length at
	 * least N.
	 *
	 * A DeformationField creating with the resulting {@link RandomAccessibleInterval}
	 * will give the same results as the transform inside its Interval.
	 *
     * @param <T> the type of the deformation field
	 * @param transform
	 *            the {@link RealTransform} to convert
	 * @param pixelToPhysical
	 * 			  the transform from coordinates in the {@link RandomAccessibleInterval} to
	 * 		      physical units
	 * @param deformationField
	 *            the {@link RandomAccessibleInterval} into which the
	 *            displacement field will be written
	 */
	@Deprecated
	public static < T extends RealType< T > > void fromRealTransform(
			final RealTransform transform,
			final AffineGet pixelToPhysical,
			final RandomAccessibleInterval< T > deformationField )
	{
		assert deformationField.numDimensions() == ( transform.numSourceDimensions() + 1 );
		assert deformationField.dimension( deformationField.numDimensions() - 1 ) >= transform.numSourceDimensions();

		final int N = transform.numSourceDimensions();
		final RealPoint p = new RealPoint( transform.numTargetDimensions() );
		final RealPoint q = new RealPoint( transform.numTargetDimensions() );

		final CompositeIntervalView< T, ? extends GenericComposite< T > > col = Views.collapse( deformationField );
		final Cursor< ? extends GenericComposite< T > > c = Views.flatIterable( col ).cursor();
		while ( c.hasNext() )
		{
			final GenericComposite< T > displacementVector = c.next();

			// transform the location of the cursor
			// and store the displacement
			pixelToPhysical.apply( c, p );
			transform.apply( p, q );

			for ( int i = 0; i < N; i++ )
				displacementVector.get( i ).setReal( q.getDoublePosition( i ) - p.getDoublePosition( i ) );
		}
	}

	/**
	 * Converts a {@link RealTransform} into a deformation field.
	 *
	 * Writes the result into the passed {@link RandomAccessibleInterval}. If
	 * the transform has N source dimensions, then the deformation field must
	 * have at least N+1 dimensions where the last dimensions of of length at
	 * least N.
	 *
	 * A DeformationField creating with the resulting {@link RandomAccessibleInterval}
	 * will give the same results as the transform inside its Interval.
	 *
     * @param <T> the type of the deformation field
	 * @param transform
	 *            the {@link RealTransform} to convert
	 * @param pixelToPhysical
	 * 			  the transform from coordinates in the {@link RandomAccessibleInterval} to
	 * 		      physical units
	 * @param deformationField
	 *            the {@link RandomAccessibleInterval} into which the
	 *            displacement field will be written
	 * @param nThreads
	 *            the number of threads
	 */
	@Deprecated
	public static < T extends RealType< T > > void fromRealTransform( final RealTransform transform,
			final AffineGet pixelToPhysical,
			final RandomAccessibleInterval< T > deformationField,
			final int nThreads)
	{
		assert deformationField.numDimensions() == ( transform.numSourceDimensions() + 1 );
		assert deformationField.dimension( deformationField.numDimensions() - 1 ) >= transform.numSourceDimensions();

		final int ndims = transform.numSourceDimensions();
		final long[] splitPoints = new long[ nThreads + 1 ];
		long N;
		final int dim2split;
		if( ndims == 2 )
		{
			N = deformationField.dimension( 1 );
			dim2split = 1;
		}
		else
		{
			N = deformationField.dimension( 2 );
			dim2split = 2;
		}

		final long del = ( N / nThreads );
		splitPoints[ 0 ] = 0;
		splitPoints[ nThreads ] = deformationField.dimension( dim2split );
		for( int i = 1; i < nThreads; i++ )
		{
			splitPoints[ i ] = splitPoints[ i - 1 ] + del;
		}

		final ExecutorService threadPool = Executors.newFixedThreadPool( nThreads );
		final LinkedList<Callable<Boolean>> jobs = new LinkedList<Callable<Boolean>>();

		for( int i = 0; i < nThreads; i++ )
		{
			final long start = splitPoints[ i ];
			final long end   = splitPoints[ i+1 ];

			final RealTransform transformCopy = transform.copy();
			final RealTransform toPhysicalCopy = pixelToPhysical.copy();

			jobs.add( new Callable<Boolean>()
			{
				@Override
				public Boolean call()
				{
					try
					{
						final RealPoint p = new RealPoint( transform.numTargetDimensions() );
						final RealPoint q = new RealPoint( transform.numTargetDimensions() );

						final FinalInterval subItvl = BigWarpExporter.getSubInterval( deformationField, dim2split, start, end );
						final CompositeIntervalView< T, ? extends GenericComposite< T > > col = Views.collapse( deformationField );
						final IntervalView< ? extends GenericComposite< T > > subTgt = Views.interval( col, subItvl );

						final Cursor< ? extends GenericComposite< T > > c = Views.flatIterable( subTgt ).cursor();
						while ( c.hasNext() )
						{
							final GenericComposite< T > displacementVector = c.next();

							// transform the location of the cursor
							// and store the displacement
							toPhysicalCopy.apply( c, p );
							transformCopy.apply( p, q );

							for ( int i = 0; i < ndims; i++ )
								displacementVector.get( i ).setReal( q.getDoublePosition( i ) - p.getDoublePosition( i ) );
						}
						return true;
					}
					catch( final Exception e )
					{
						e.printStackTrace();
					}
					return false;
				}
			});
		}
		try
		{
			final List< Future< Boolean > > futures = threadPool.invokeAll( jobs );
			for( final Future<Boolean> f : futures )
					f.get();

			threadPool.shutdown(); // wait for all jobs to finish
		}
		catch ( final InterruptedException e1 )
		{
			e1.printStackTrace();
		}
		catch ( final ExecutionException e )
		{
			e.printStackTrace();
		}
	}

	public static Compression getCompression( final String compressionArg )
	{
		switch (compressionArg) {
		case N5ScalePyramidExporter.GZIP_COMPRESSION:
			return new GzipCompression();
		case N5ScalePyramidExporter.LZ4_COMPRESSION:
			return new Lz4Compression();
		case N5ScalePyramidExporter.XZ_COMPRESSION:
			return new XzCompression();
		case N5ScalePyramidExporter.RAW_COMPRESSION:
			return new RawCompression();
		case N5ScalePyramidExporter.BLOSC_COMPRESSION:
			return new BloscCompression();
		case N5ScalePyramidExporter.ZSTD_COMPRESSION:
			return new ZstandardCompression();
		default:
			return new RawCompression();
		}
	}

	/**
	 * A helper that stores the parameters for export
	 * and can prompt the user for these parameters.
	 *
	 */
	public static class DeformationFieldExportParameters
	{
		public final String landmarkPath;
		public final boolean ignoreAffine;
		public final String option;
		public final String inverseOption;
		public final boolean virtual;
		public final int nThreads;
		public final String format;

		public final long[] size;
		public final double[] spacing;
		public final double[] offset;
		public final String unit;

		public final String n5Base;
		public final String n5Dataset;
		public final Compression compression;
		public final int[] blockSize;

		public final DTYPE dataType;
		public final double maxQuantizationError;

		public final double inverseTolerance;
		public final int inverseMaxIterations;

		public final boolean createScene;

		public DeformationFieldExportParameters(
				final String landmarkPath,
				final boolean ignoreAffine,
				final String option,
				final DTYPE dataType,
				final double maxQuantizationError,
				final String inverseOption,
				final double inverseTolerance,
				final int inverseMaxIterations,
				final boolean virtual,
				final int nThreads,
				final String format,
				final long[] size,
				final double[] spacing,
				final double[] offset,
				final String unit,
				final String n5Base,
				final String n5Dataset,
				final int[] blockSize,
				final Compression compression )
		{
			this( landmarkPath, ignoreAffine, option, dataType, maxQuantizationError, inverseOption, inverseTolerance, inverseMaxIterations,
					virtual, nThreads, format, size, spacing, offset, unit, n5Base, n5Dataset, blockSize, compression, false );
		}

		public DeformationFieldExportParameters(
				final String landmarkPath,
				final boolean ignoreAffine,
				final String option,
				final DTYPE dataType,
				final double maxQuantizationError,
				final String inverseOption,
				final double inverseTolerance,
				final int inverseMaxIterations,
				final boolean virtual,
				final int nThreads,
				final String format,
				final long[] size,
				final double[] spacing,
				final double[] offset,
				final String unit,
				final String n5Base,
				final String n5Dataset,
				final int[] blockSize,
				final Compression compression,
				final boolean createScene )
		{
			this.landmarkPath = landmarkPath;
			this.ignoreAffine = ignoreAffine;
			this.option = option;

			this.dataType = dataType;
			this.maxQuantizationError = maxQuantizationError;

			this.inverseOption = inverseOption;
			this.inverseTolerance = inverseTolerance;
			this.inverseMaxIterations = inverseMaxIterations;

			this.virtual = virtual;
			this.nThreads = nThreads;
			this.format = format;

			this.size = size;
			this.spacing = spacing;
			this.offset = offset;
			this.unit = unit;

			this.n5Base = n5Base;
			this.n5Dataset = n5Dataset;
			this.blockSize  = blockSize;
			this.compression = compression;

			this.createScene = createScene;
		}

		public boolean flatten()
		{
			return option.equals( flattenOption );
		}

		public static DeformationFieldExportParameters fromDialog(
				final boolean promptLandmarks,
				final boolean promptReference )
		{
			final GenericDialogPlus gd = new GenericDialogPlus( "BigWarp to Deformation" );
			gd.addMessage( "Deformation field export:" );
			if( promptLandmarks )
			{
				gd.addFileField( "landmarks_image_file", "" );
			}

			gd.addCheckbox( "Split affine part", false );

			final String[] choices = new String[] { flattenOption, sequenceOption };
			gd.addChoice( "type", choices, flattenOption );

			final String[] dataTypeChoices = new String[]{
					DTYPE.BYTE.toString(),
					DTYPE.SHORT.toString(),
					DTYPE.FLOAT.toString(),
					DTYPE.DOUBLE.toString()
			};
			gd.addChoice("dataType", dataTypeChoices, DTYPE.FLOAT.toString());
			gd.addNumericField("quantizationError", 0.01);

			final String[] invChoices = new String[] { INVERSE_OPTIONS.FORWARD.toString(), INVERSE_OPTIONS.INVERSE.toString(), INVERSE_OPTIONS.BOTH.toString() };
			gd.addChoice( "direction", invChoices, INVERSE_OPTIONS.FORWARD.toString() );

			gd.addCheckbox( "virtual", false );
			gd.addNumericField( "threads", 1, 0 );
			gd.addStringField( "format", ExportDisplacementFieldFrame.FMT_NGFF );
			gd.addMessage( "Size and spacing" );

			final int[] ids = WindowManager.getIDList();
			if( promptReference )
			{
				final String[] titles = new String[ ids.length + 1 ];
				for ( int i = 0; i < ids.length; ++i )
				{
					titles[ i ] = ( WindowManager.getImage( ids[ i ] ) ).getTitle();
				}
				titles[ ids.length ] = "None";

				final String current = WindowManager.getCurrentImage().getTitle();
				gd.addChoice( "reference_image", titles, current );
			}
			gd.addStringField( "output size", "");
			gd.addStringField( "output spacing", "");
			gd.addStringField( "output offset", "");
			gd.addStringField( "output unit", "pixel");

			gd.addMessage( "Leave n5 path empty to export as ImagePlus" );
			gd.addDirectoryOrFileField( "n5 root path", "" );
			gd.addStringField( "n5 dataset", N5DisplacementField.FORWARD_ATTR );
			gd.addStringField( "n5 block size", "32,32,32");
			gd.addChoice( "n5 compression", compressionOptions, N5ScalePyramidExporter.GZIP_COMPRESSION );
			gd.addCheckbox( "create_ngff_scene", false );
			gd.showDialog();

			if ( gd.wasCanceled() )
				return null;

			String landmarkPath = null;
			if( promptLandmarks )
				landmarkPath = gd.getNextString();

			final boolean ignoreAffine = gd.getNextBoolean();
			final String option = gd.getNextChoice();

			final DTYPE dataType = DTYPE.valueOf(gd.getNextChoice());
			final double maxQuantizationError = gd.getNextNumber();

			final String direction = gd.getNextChoice();
			final boolean virtual = gd.getNextBoolean();
			final int nThreads = ( int ) gd.getNextNumber();
			final String format = gd.getNextString();

			ImagePlus ref_imp = null;
			if( promptReference )
			{
				final int idx = ids[ gd.getNextChoiceIndex() ] ;
				if( idx < ids.length )
					ref_imp = WindowManager.getImage( idx );
			}

			final String sizeString = gd.getNextString();
			final String spacingString = gd.getNextString();
			final String offsetString = gd.getNextString();
			final String unitString = gd.getNextString();

			final String n5Base = gd.getNextString();
			final String n5Dataset = gd.getNextString();
			final String n5BlockSizeString = gd.getNextString();
			final String n5CompressionString = gd.getNextChoice();
			final boolean createScene = gd.getNextBoolean();

			final Compression compression = getCompression( n5CompressionString );
			final int[] blockSize = n5BlockSizeString.isEmpty() ? null :
				Arrays.stream( n5BlockSizeString.split( "," ) ).mapToInt( Integer::parseInt ).toArray();

			final long[] size;
			final double[] spacing;
			final double[] offset;
			String unit = "pixel";
			if( ref_imp == null )
			{
				if( !sizeString.isEmpty())
					size = Arrays.stream( sizeString.split( "," ) ).mapToLong( Long::parseLong ).toArray();
				else
					size = null;

				if( !spacingString.isEmpty() )
					spacing = Arrays.stream( spacingString.split( "," ) ).mapToDouble( Double::parseDouble ).toArray();
				else
					spacing = null;

				if( !offsetString.isEmpty() )
					offset = Arrays.stream( offsetString.split( "," ) ).mapToDouble( Double::parseDouble ).toArray();
				else
					offset = null;

				if( !unitString.isEmpty() )
					unit = unitString;
			}
			else
			{
				int nd = 2;
				if ( ref_imp.getNSlices() > 1 )
					nd = 3;

				// account for physical units of reference image
				spacing = new double[ nd ];
				offset = new double[ nd ];
				spacing[ 0 ] = ref_imp.getCalibration().pixelWidth;
				spacing[ 1 ] = ref_imp.getCalibration().pixelHeight;

				offset[ 0 ] = ref_imp.getCalibration().xOrigin;
				offset[ 1 ] = ref_imp.getCalibration().yOrigin;

				if ( nd > 2 )
				{
					spacing[ 2 ] = ref_imp.getCalibration().pixelDepth;
					offset[ 2 ] = ref_imp.getCalibration().zOrigin;
				}

				size = BigWarpToDeformationFieldPlugIn.dimensionsFromImagePlus( ref_imp );
			}

			return new DeformationFieldExportParameters(
					landmarkPath,
					ignoreAffine,
					option,
					dataType, maxQuantizationError,
					direction, 0.5, 200,
					virtual,
					nThreads,
					format,
					size,
					spacing,
					offset,
					unit,
					n5Base,
					n5Dataset,
					blockSize,
					compression,
					createScene );
		}

		public JFrame makeDialog()
		{
			final ExportDisplacementFieldFrame frame = new ExportDisplacementFieldFrame( null );
			return frame;
		}

	}

}

